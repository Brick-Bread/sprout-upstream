package me.zephrynis.sprout

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.json.JSONException
import org.json.JSONObject

/** A newer version, as the small file at the update address describes it. That may have come over plain http. */
class Release(val versionCode: Long, val apk: String, val sha256: String, val size: Long) {
    companion object {
        private const val MOST_BYTES = 100L * 1024 * 1024

        /** Null if it makes no sense, or if the app would come from somewhere else than [address], where the file is from. */
        fun read(address: String, json: String): Release? = try {
            val file = JSONObject(json)
            val apk = URI(address).resolve(file.getString("apk")).toString()
            val origin = Server.candidates(address).firstOrNull()
            Release(file.getLong("versionCode"), apk, file.getString("sha256").lowercase(), file.getLong("size"))
                .takeIf { origin != null && Server.owns(origin, Uri.parse(apk)) && it.size in 1..MOST_BYTES }
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Finds, checks and installs newer versions of the app. [address] is that of the file about the newest one. */
class Updater(private val context: Context, private val address: String, private val fetcher: Fetcher = Fetcher()) {
    enum class Outcome {
        UP_TO_DATE,
        UNREACHABLE,

        /** Installing it would close the app in front of someone who did not ask for that. */
        WAITING,

        /** Android has it now, and goes on with [onProgress]. */
        INSTALLING,

        /** It is not what it should be, or Android would not take it. */
        FAILED,

        /** The same version was already tried today. */
        PUT_OFF,
    }

    private val memory = memory(context)
    private val packages = context.packageManager

    /** Takes as long as the download. [isAsked]: someone is waiting for it, and may be interrupted. */
    fun look(isAsked: Boolean): Outcome = synchronized(Updater) {
        memory.edit().putLong(LOOKED_AT, System.currentTimeMillis()).apply()
        val release = latest() ?: return Outcome.UNREACHABLE
        if (release.versionCode <= versionOf(installed())) {
            folder(context).deleteRecursively()
            return Outcome.UP_TO_DATE
        }
        if (!isAsked && wasTriedToday(release)) return Outcome.PUT_OFF
        val apk = try {
            download(release)
        } catch (_: IOException) {
            return Outcome.UNREACHABLE
        }
        if (!isGenuine(apk, release)) {
            remember(release)
            folder(context).deleteRecursively()
            return Outcome.FAILED
        }
        if (!isAsked && isOnScreen()) return Outcome.WAITING
        if (fetcher.isStopped) return Outcome.UNREACHABLE
        remember(release)
        return if (install(apk)) Outcome.INSTALLING else Outcome.FAILED
    }

    private fun latest(): Release? = try {
        val file = ByteArrayOutputStream()
        if (fetcher.fetch(address, MOST_BYTES_OF_FILE, file) == 200) Release.read(address, file.toString("UTF-8")) else null
    } catch (_: IOException) {
        null
    }

    /** What an earlier look fetched is still there if it had to wait. */
    private fun download(release: Release): File {
        val apk = File(folder(context), "${release.versionCode}.apk")
        if (apk.isFile && matches(apk, release)) return apk
        folder(context).deleteRecursively()
        folder(context).mkdirs()
        val status = apk.outputStream().use { fetcher.fetch(release.apk, release.size, it) }
        if (status != 200) throw IOException("The update answers with $status")
        return apk
    }

    private fun matches(apk: File, release: Release): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        apk.forEachBlock { bytes, count -> digest.update(bytes, 0, count) }
        return apk.length() == release.size && digest.digest().toHexString() == release.sha256
    }

    /** Android refuses other signers as well, but only after it has asked people about it. */
    private fun isGenuine(apk: File, release: Release): Boolean {
        if (!matches(apk, release)) return false
        val update = packages.getPackageArchiveInfo(apk.path, SIGNERS) ?: return false
        val installed = installed()
        return update.packageName == installed.packageName &&
            versionOf(update) == release.versionCode &&
            versionOf(update) > versionOf(installed) &&
            signersOf(update).isNotEmpty() &&
            signersOf(update) == signersOf(installed)
    }

    private fun installed() = packages.getPackageInfo(context.packageName, SIGNERS)

    private fun install(apk: File): Boolean {
        val installer = packages.packageInstaller
        // Such as one that was never confirmed.
        installer.mySessions.forEach { abandon(installer, it.sessionId) }
        val parameters = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        var id = NO_SESSION
        return try {
            id = installer.createSession(parameters)
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                memory.edit().putInt(SESSION, id).apply()
                // Android adds how it went to this one, so it has to be mutable. It can only reach our own receiver.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val progress = Intent(context, UpdateReceiver::class.java).setAction(PROGRESS)
                session.commit(PendingIntent.getBroadcast(context, id, progress, mutable or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
            // The session has a copy of its own.
            folder(context).deleteRecursively()
            true
        } catch (_: IOException) {
            abandon(installer, id)
            false
        } catch (_: SecurityException) {
            // Whoever manages the phone may not allow it.
            abandon(installer, id)
            false
        }
    }

    private fun abandon(installer: PackageInstaller, id: Int) {
        try {
            if (id != NO_SESSION) installer.abandonSession(id)
        } catch (_: SecurityException) {
            // It is gone already.
        }
    }

    /** Not if people have allowed it only since then. Android likely needs to ask nothing more now. */
    private fun wasTriedToday(release: Release) =
        memory.getLong(TRIED, 0) == release.versionCode &&
            memory.getBoolean(TRIED_ALLOWED, false) == packages.canRequestPackageInstalls() &&
            System.currentTimeMillis() - memory.getLong(TRIED_AT, 0) in 0..DAY_MS

    private fun remember(release: Release) = memory.edit()
        .putLong(TRIED, release.versionCode)
        .putLong(TRIED_AT, System.currentTimeMillis())
        .putBoolean(TRIED_ALLOWED, packages.canRequestPackageInstalls())
        .apply()

    companion object {
        const val PROGRESS = "me.zephrynis.sprout.UPDATE_PROGRESS"
        private const val NO_SESSION = -1
        private const val MOST_BYTES_OF_FILE = 4096L
        private val DAY_MS = TimeUnit.DAYS.toMillis(1)

        private const val LOOKED_AT = "looked_at"
        /** The version that was last handed to Android or refused, and when. It is not tried again on the same day. */
        private const val TRIED = "tried"
        private const val TRIED_AT = "tried_at"
        /** Whether the app was allowed to install anything then. */
        private const val TRIED_ALLOWED = "tried_allowed"
        /** The installation that is going on. */
        private const val SESSION = "session"

        private fun memory(context: Context) = context.getSharedPreferences("update", Context.MODE_PRIVATE)

        private fun folder(context: Context) = File(context.cacheDir, "update")

        /** In milliseconds. Negative if the clock was set back. */
        fun sinceLastLook(context: Context) = System.currentTimeMillis() - memory(context).getLong(LOOKED_AT, 0)

        /** After an update. */
        fun tidyUp(context: Context) {
            folder(context).deleteRecursively()
            Notifications.removeUpdate(context)
        }

        /** What Android says about an installation: that it needs a yes, or how it ended. */
        fun onProgress(context: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, NO_SESSION) != memory(context).getInt(SESSION, NO_SESSION)) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Notifications.removeUpdate(context)
                // One that people have just declined themselves needs no words.
                val isBroken = status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED
                if (isBroken && isOnScreen()) say(context, R.string.update_failed)
                return
            }
            @Suppress("DEPRECATION") // What replaces it is not there before Android 13.
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            // If installing is not allowed yet, Android's question leads to that setting first and then goes on.
            val isAllowed = context.packageManager.canRequestPackageInstalls()
            if (isOnScreen()) {
                if (!isAllowed) say(context, R.string.update_allow_first)
                context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                // Android does not let an app open anything from the background.
                Notifications.showUpdate(context, confirmation, context.getString(if (isAllowed) R.string.update_ready_text else R.string.update_allow_first))
            }
        }

        private fun say(context: Context, message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

        // Before Android 11, the signers of a file are only read if the older flag is there too.
        @SuppressLint("PackageManagerGetSignatures") // It warns of looking at one signer only. All of them are compared.
        @Suppress("DEPRECATION")
        private val SIGNERS = PackageManager.GET_SIGNATURES or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

        @Suppress("DEPRECATION")
        private fun signersOf(app: PackageInfo) =
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) app.signingInfo?.apkContentsSigners else app.signatures).orEmpty().toSet()

        @Suppress("DEPRECATION")
        private fun versionOf(app: PackageInfo) =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) app.longVersionCode else app.versionCode.toLong()
    }
}
