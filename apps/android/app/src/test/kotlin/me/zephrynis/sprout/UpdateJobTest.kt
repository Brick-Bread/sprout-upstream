package me.zephrynis.sprout

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import java.io.File
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class UpdateJobTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val packages = app.packageManager
    private val server = TestServer()
    private val apk = "the new version".toByteArray()
    private val cached = File(app.cacheDir, "update/2.apk")

    @Before
    fun prepare() {
        showApp(false)
        shadowOf(packages).getInternalMutablePackageInfo(app.packageName).apply {
            longVersionCode = 1
            signingInfo = signedBy("aa")
        }
        offer()
        contain()
    }

    @After
    fun close() = server.close()

    private fun signedBy(vararg certificates: String) = Shadow.newInstanceOf(SigningInfo::class.java).also { info ->
        shadowOf(info).setSignatures(certificates.map { Signature(it) }.toTypedArray())
    }

    /** What the file about the newest version says. */
    private fun offer(
        version: Int = 2,
        file: String = "sprout.apk",
        size: Int = apk.size,
        sha256: String = MessageDigest.getInstance("SHA-256").digest(apk).toHexString(),
    ) {
        server.pages["/app/latest.json"] =
            TestServer.Page("""{"versionCode": $version, "versionName": "2.0", "apk": "$file", "sha256": "$sha256", "size": $size}""")
        server.pages["/app/sprout.apk"] = TestServer.Page(apk)
    }

    /** What is really in the package. */
    private fun contain(name: String = app.packageName, version: Long = 2, vararg signers: String = arrayOf("aa")) {
        val info = PackageInfo().apply {
            packageName = name
            longVersionCode = version
            signingInfo = signedBy(*signers)
        }
        shadowOf(packages).setPackageArchiveInfo(cached.path, info)
    }

    private fun look(isAsked: Boolean = false) = Updater(app, "${server.address}/app/latest.json").look(isAsked)

    private fun sessions() = packages.packageInstaller.mySessions

    private fun fetched() = server.requests.map { it.first().split(' ')[1] }

    private fun progress(status: Int, session: Int = sessions().single().sessionId) = UpdateReceiver().onReceive(
        app,
        Intent(Updater.PROGRESS)
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
            .putExtra(PackageInstaller.EXTRA_STATUS, status)
            .putExtra(Intent.EXTRA_INTENT, Intent("confirm")),
    )

    private fun shown() = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }

    @Test
    fun `installs a newer version`() {
        assertEquals(Updater.Outcome.INSTALLING, look())
        assertEquals(app.packageName, sessions().single().appPackageName)
        assertFalse("nothing is left over", cached.exists())
    }

    @Test
    fun `leaves it at that if there is nothing newer`() {
        for (version in listOf(1, 0, -5)) {
            offer(version)
            assertEquals(Updater.Outcome.UP_TO_DATE, look())
        }
        assertEquals(setOf("/app/latest.json"), fetched().toSet())
    }

    @Test
    fun `refuses a package that is not the one described`() {
        fun assertRefused() {
            assertEquals(Updater.Outcome.FAILED, look(isAsked = true))
            assertFalse(cached.exists())
        }
        offer(sha256 = "0".repeat(64))
        assertRefused()
        offer(size = apk.size + 1)
        assertRefused()

        offer()
        contain(name = "com.example.other")
        assertRefused()
        contain(version = 3)
        assertRefused()
        contain(signers = arrayOf("bb"))
        assertRefused()
        contain(signers = arrayOf("aa", "bb"))
        assertRefused()
        contain(signers = emptyArray())
        assertRefused()
        shadowOf(packages).setPackageArchiveInfo(cached.path, null)
        assertRefused()
        assertEquals(emptyList<Any>(), sessions())
    }

    @Test
    fun `reads no more than was announced`() {
        offer(size = apk.size - 1)
        assertEquals(Updater.Outcome.UNREACHABLE, look())
        for (size in listOf(0, -1, Int.MAX_VALUE)) {
            offer(size = size)
            assertEquals(Updater.Outcome.UNREACHABLE, look())
        }
        assertEquals(1, fetched().count { it == "/app/sprout.apk" })
    }

    @Test
    fun `fetches nothing from another host`() {
        TestServer().use { other ->
            other.pages["/app/sprout.apk"] = TestServer.Page(apk)
            for (file in listOf("${other.address}/app/sprout.apk", other.address.removePrefix("http:") + "/app/sprout.apk", "file:///etc/hosts")) {
                offer(file = file)
                assertEquals(Updater.Outcome.UNREACHABLE, look())
            }
            offer()
            server.pages["/app/sprout.apk"] = TestServer.Page(status = 302, headers = "Location: ${other.address}/app/sprout.apk\r\n")
            assertEquals(Updater.Outcome.UNREACHABLE, look())
            assertEquals(emptyList<Any>(), other.requests)
        }
    }

    @Test
    fun `says so if there is no proper answer`() {
        for (page in listOf(TestServer.Page("<!doctype html>"), TestServer.Page("{}"), TestServer.Page(status = 500))) {
            server.pages["/app/latest.json"] = page
            assertEquals(Updater.Outcome.UNREACHABLE, look())
        }
        server.close()
        assertEquals(Updater.Outcome.UNREACHABLE, look())
    }

    @Test
    fun `waits until the app was left, and fetches it only once`() {
        showApp(true)
        assertEquals(Updater.Outcome.WAITING, look())
        assertEquals(emptyList<Any>(), sessions())
        showApp(false)
        assertEquals(Updater.Outcome.INSTALLING, look())
        assertEquals(1, fetched().count { it == "/app/sprout.apk" })
    }

    @Test
    fun `does not wait for someone who asked`() {
        showApp(true)
        assertEquals(Updater.Outcome.INSTALLING, look(isAsked = true))
    }

    @Test
    fun `asks about the same version once a day`() {
        assertEquals(Updater.Outcome.INSTALLING, look())
        assertEquals(Updater.Outcome.PUT_OFF, look())
        assertEquals(Updater.Outcome.INSTALLING, look(isAsked = true))
        assertEquals("the one before is given up", 1, sessions().size)

        val memory = app.getSharedPreferences("update", 0)
        memory.edit().putLong("tried_at", System.currentTimeMillis() - 25L * 60 * 60 * 1000).apply()
        assertEquals(Updater.Outcome.INSTALLING, look())
    }

    @Test
    fun `asks again soon once people allow it`() {
        shadowOf(packages).setCanRequestPackageInstalls(false)
        assertEquals(Updater.Outcome.INSTALLING, look())
        assertEquals(Updater.Outcome.PUT_OFF, look())
        shadowOf(packages).setCanRequestPackageInstalls(true)
        assertEquals(Updater.Outcome.INSTALLING, look())
        assertEquals(Updater.Outcome.PUT_OFF, look())
    }

    @Test
    fun `asks with a notification, or right away if the app is on the screen`() {
        look()
        shadowOf(packages).setCanRequestPackageInstalls(true)
        progress(PackageInstaller.STATUS_PENDING_USER_ACTION)
        val notification = shown().single()
        assertEquals("Tap to install it.", notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("confirm", shadowOf(notification.contentIntent).savedIntent.action)
        assertTrue(notification.contentIntent.isImmutable)
        assertNull(shadowOf(app).nextStartedActivity)

        showApp(true)
        progress(PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertEquals("confirm", shadowOf(app).nextStartedActivity.action)
        assertNull(ShadowToast.getTextOfLatestToast())

        progress(PackageInstaller.STATUS_FAILURE_ABORTED)
        assertEquals(emptyList<Any>(), shown())
        assertNull(ShadowToast.getTextOfLatestToast())
        progress(PackageInstaller.STATUS_FAILURE_INCOMPATIBLE)
        assertEquals("The update could not be installed.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `explains that it needs the permission first`() {
        look()
        shadowOf(packages).setCanRequestPackageInstalls(false)
        progress(PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertEquals("Allow Sprout to install apps, so that it can update itself.", shown().single().extras.getString(Notification.EXTRA_TEXT))
        showApp(true)
        progress(PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertEquals("Allow Sprout to install apps, so that it can update itself.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `listens to its own installation only`() {
        look()
        progress(PackageInstaller.STATUS_PENDING_USER_ACTION, session = 99)
        assertEquals(emptyList<Any>(), shown())
        val receiver = packages.getReceiverInfo(android.content.ComponentName(app, UpdateReceiver::class.java), PackageManager.MATCH_ALL)
        assertFalse(receiver.exported)
    }

    @Test
    fun `is off without an address`() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        UpdateJob.schedule(app, isOn = true)
        assertEquals(2, scheduler.allPendingJobs.size)
        UpdateJob.schedule(app, isOn = false)
        assertEquals(emptyList<Any>(), scheduler.allPendingJobs)

        // Builds that have one are tested too.
        assumeFalse(UpdateJob.isOn)
        UpdateJob.schedule(app)
        assertEquals(emptyList<Any>(), scheduler.allPendingJobs)
        UpdateJob.checkNow(app)
        assertEquals(emptyList<Any>(), server.requests)
    }

    @Test
    fun `looks regularly, and soon after a start unless it just did`() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        look()
        UpdateJob.schedule(app, isOn = true)
        val job = scheduler.allPendingJobs.single()
        assertEquals(6 * 60 * 60 * 1000L, job.intervalMillis)
        assertTrue(job.isPersisted)

        app.getSharedPreferences("update", 0).edit().putLong("looked_at", System.currentTimeMillis() - 61 * 60 * 1000).apply()
        UpdateJob.schedule(app, isOn = true)
        assertEquals(2, scheduler.allPendingJobs.size)
        assertEquals("the interval was not started anew", 1, scheduler.allPendingJobs.count { it === job })
    }

    @Test
    fun `goes on after an update`() {
        Server.remember(app, server.address)
        look()
        progress(PackageInstaller.STATUS_PENDING_USER_ACTION)
        UpdateReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(emptyList<Any>(), shown())
        assertNotNull(app.getSystemService(JobScheduler::class.java).allPendingJobs.single { it.service.className == InboxJob::class.java.name })
    }
}
