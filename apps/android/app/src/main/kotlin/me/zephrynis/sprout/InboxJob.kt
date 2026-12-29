package me.zephrynis.sprout

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.webkit.CookieManager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONException
import org.json.JSONObject

/** Looks for news in the inbox every now and then, also while the app is closed. */
class InboxJob : JobService() {
    override fun onStartJob(parameters: JobParameters): Boolean {
        val fetcher = Fetcher()
        running = fetcher
        thread(name = "inbox") {
            InboxCheck(applicationContext, fetcher).run()
            if (!fetcher.isStopped) jobFinished(parameters, false)
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        running?.stop()
        return true
    }

    companion object {
        private const val JOB = 1

        /** The shortest that Android allows. It takes longer while the phone sleeps or the app is rarely used. */
        private val INTERVAL_MS = TimeUnit.MINUTES.toMillis(15)

        @Volatile
        private var running: Fetcher? = null

        /** Has the inbox checked from now on. Does nothing if it already is. */
        fun schedule(context: Context) {
            Notifications.createInboxChannel(context)
            val scheduler = context.getSystemService(JobScheduler::class.java)
            // Scheduling it again would start the interval anew, and with every start of the app put the check off.
            if (scheduler.getPendingJob(JOB) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB, ComponentName(context, InboxJob::class.java))
                    .setPeriodic(INTERVAL_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build(),
            )
        }

        /** Stops checking, and forgets what was seen: for when the app leaves a server. */
        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB)
            running?.stop()
            InboxCheck.forget(context)
        }
    }
}

/** One look at the inbox. Once [fetcher] is stopped, it shows and remembers nothing any more. */
class InboxCheck(private val context: Context, private val fetcher: Fetcher = Fetcher()) {
    private val memory = memory(context)

    fun run() {
        val address = Server.address(context) ?: return
        val inbox = "$address/api/notifications?include=pull_requests,agents"
        val cookies = try {
            // All of them, as from a browser: a proxy in front of Sprout may have a sign-in of its own.
            CookieManager.getInstance().getCookie(inbox).orEmpty()
        } catch (_: RuntimeException) {
            // The phone has no WebView at the moment, for example because it is being updated.
            return
        }
        val session = cookies.split(';').map { it.trim() }.find { it.startsWith("$SESSION_COOKIE=") }?.let(::fingerprint)
        if (session == null) return unlessStopped { sessionIsGone() }
        if (fingerprint(cookies) == memory.getString(ENDED, null)) return

        try {
            // The inbox is that of the workspace that is open, and does not say which one that is.
            val account = ask("$address/api/auth/session", cookies) ?: return
            val workspace = JSONObject(account).getJSONObject("workspace").getString("id")
            val news = News.readAll(context.resources, ask(inbox, cookies) ?: return)
            unlessStopped { learn(session, workspace, news) }
        } catch (_: IOException) {
            // The next check may have more luck.
        } catch (_: JSONException) {
            // Not a server that this app understands.
        }
    }

    /** What the server answers, or null if that is of no use. */
    private fun ask(address: String, cookies: String): String? {
        val answer = ByteArrayOutputStream()
        val status = fetcher.fetch(address, MOST_BYTES, answer, cookies)
        if (status == 401) unlessStopped { sessionEnded(cookies) }
        return if (status == 200) answer.toString("UTF-8") else null
    }

    private fun learn(session: String, workspace: String, news: List<News>) {
        // After signing in or opening another workspace, everything there is counts as seen. It would be a flood otherwise.
        val isSignedInAnew = session != memory.getString(SESSION, null)
        val isFirst = isSignedInAnew || workspace != memory.getString(WORKSPACE, null)
        val since = if (isSignedInAnew) System.currentTimeMillis() else memory.getLong(SINCE, 0)
        if (isFirst) forget(context)
        val seen = memory.getStringSet(SEEN, null).orEmpty()
        val oldest = memory.getLong(OLDEST, Long.MIN_VALUE)
        // The server sends the newest 200, so older ones turn up when some of those are deleted. They are not new.
        val fresh = news.filter { !isFirst && it.isUnread && it.id !in seen && it.createdAt >= oldest }

        val memorized = memory.edit()
            .putStringSet(SEEN, news.mapTo(HashSet()) { it.id })
            .putLong(OLDEST, news.minOfOrNull { it.createdAt } ?: Long.MIN_VALUE)
        if (isFirst) memorized.putString(SESSION, session).putString(WORKSPACE, workspace).putLong(SINCE, since)
        memorized.apply()

        Notifications.keepNews(context, news.filter { it.isUnread }.mapTo(HashSet()) { it.id })
        if (fresh.isNotEmpty() && !isOnScreen()) Notifications.showNews(context, fresh)
    }

    private fun sessionEnded(cookies: String) {
        forget(context)
        memory.edit().putString(ENDED, fingerprint(cookies)).apply()
        // Whoever is looking at the app sees that it asks them to sign in.
        if (!isOnScreen()) Notifications.showSignedOut(context)
    }

    /**
     * The WebView drops the cookie when the session's 30 days are over, so the server never gets to say that it ended.
     * One that is gone sooner belonged to someone who signed out, who needs no telling.
     */
    private fun sessionIsGone() {
        if (!memory.contains(SESSION)) return
        val hasExpired = System.currentTimeMillis() - memory.getLong(SINCE, 0) > ALMOST_A_SESSION_MS
        forget(context)
        if (hasExpired && !isOnScreen()) Notifications.showSignedOut(context)
    }

    /** Leaving a server stops the check first and then forgets, so nothing may be remembered after that. */
    private fun unlessStopped(action: () -> Unit) = synchronized(InboxCheck) { if (!fetcher.isStopped) action() }

    companion object {
        private const val SESSION_COOKIE = "sprout_session"
        private const val MOST_BYTES = 2L * 1024 * 1024
        private val ALMOST_A_SESSION_MS = TimeUnit.DAYS.toMillis(29)

        /** The session that the rest is about, by its fingerprint: it opens the account, so it stays in one place. */
        private const val SESSION = "session"
        /** When it was first used here. */
        private const val SINCE = "since"
        /** The workspace that was open at the last check. */
        private const val WORKSPACE = "workspace"
        /** The ids of the entries that were there at the last check, and when the oldest of them is from. */
        private const val SEEN = "seen"
        private const val OLDEST = "oldest"
        /** The cookies that were refused, by their fingerprint. All of them, as it may have been a proxy that did it. */
        private const val ENDED = "ended"

        private fun memory(context: Context) = context.getSharedPreferences("inbox", Context.MODE_PRIVATE)

        fun forget(context: Context) = synchronized(this) {
            memory(context).edit().clear().apply()
            Notifications.removeInbox(context)
        }

        private fun fingerprint(cookie: String) = MessageDigest.getInstance("SHA-256").digest(cookie.toByteArray()).toHexString()
    }
}
