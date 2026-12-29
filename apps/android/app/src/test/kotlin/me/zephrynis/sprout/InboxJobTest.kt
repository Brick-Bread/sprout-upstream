package me.zephrynis.sprout

import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.service.notification.StatusBarNotification
import android.webkit.CookieManager
import java.time.Instant
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class InboxJobTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val server = TestServer()

    @Before
    fun signIn() {
        Server.remember(app, server.address)
        signIn("first")
        openWorkspace("one")
        showApp(false)
    }

    @After
    fun close() = server.close()

    private fun signIn(session: String) = CookieManager.getInstance().setCookie(server.address, "sprout_session=$session")

    private fun openWorkspace(id: String) {
        server.pages["/api/auth/session"] = TestServer.Page("""{"user": {"id": "u0"}, "workspace": {"id": "$id", "name": "Work"}}""")
    }

    private fun entry(id: String, minute: Int = 0, read: Boolean = false) =
        """{"id": "$id", "type": "comment", "read": $read, "createdAt": "${Instant.EPOCH.plusSeconds(minute * 60L)}",
            "actor": {"id": "u1", "name": "Ada"}, "isReply": false, "issue": {"key": "ENG-$id", "title": "Fix it"}}"""

    private fun answer(vararg entries: String) = answer(TestServer.Page(entries.joinToString(",", "[", "]")))

    private fun answer(page: TestServer.Page) {
        server.pages["/api/notifications?include=pull_requests,agents"] = page
    }

    private fun check() = InboxCheck(app).run()

    private fun check(vararg entries: String) {
        answer(*entries)
        check()
    }

    private fun shown(): List<StatusBarNotification> = notifications.activeNotifications.toList()

    private fun shownIds() = shown().mapNotNull { it.tag }.toSet()

    private fun titles() = shown().map { it.notification.extras.getString(Notification.EXTRA_TITLE) }

    @Test
    fun `notifies once about what is new`() {
        check(entry("1"))
        assertEquals("the first check only remembers", emptyList<Any>(), shown())

        check(entry("2", 1), entry("1"))
        val notification = shown().single().notification
        assertEquals("Ada commented", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("ENG-2: Fix it", notification.extras.getString(Notification.EXTRA_TEXT))

        notifications.cancelAll()
        check()
        assertEquals("it was swiped away", emptyList<Any>(), shown())
    }

    @Test
    fun `does not notify about what is read or old`() {
        check(entry("5", 5), entry("4", 4))
        // The newest was deleted, so an older one is in the answer again.
        check(entry("6", 6, read = true), entry("4", 4), entry("3", 3))
        assertEquals(emptyList<Any>(), shown())
    }

    @Test
    fun `takes away what was read or deleted elsewhere`() {
        check()
        answer()
        check()
        check(entry("3", 3), entry("2", 2), entry("1", 1))
        assertEquals(setOf("1", "2", "3"), shownIds())
        assertEquals("with a summary", 4, shown().size)

        check(entry("3", 3), entry("2", 2, read = true))
        assertEquals(setOf("3"), shownIds())

        check(entry("3", 3, read = true))
        assertEquals(emptyList<Any>(), shown())
    }

    @Test
    fun `opens the page of the one that was tapped`() {
        check(entry("0"))
        check(entry("2", 2), entry("1", 1), entry("0"))
        fun pathOf(id: String) = shown().single { it.tag == id }.notification.contentIntent.let {
            assertTrue(it.isImmutable)
            shadowOf(it).savedIntent
        }
        assertTrue(pathOf("1").filterEquals(MainActivity.open(app, "")))
        assertEquals("/issues/ENG-1", pathOf("1").getStringExtra("path"))
        assertEquals("/issues/ENG-2", pathOf("2").getStringExtra("path"))
        assertEquals("/inbox", shadowOf(shown().single { it.tag == null }.notification.contentIntent).savedIntent.getStringExtra("path"))
    }

    @Test
    fun `makes one sound for many, and does not show them all`() {
        check(entry("0"))
        check(*(100 downTo 0).map { entry("$it", it) }.toTypedArray())
        assertEquals((81..100).map { "$it" }.toSet(), shownIds())
        assertTrue(shown().all { it.notification.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY })
        check(*(101 downTo 0).map { entry("$it", it) }.toTypedArray())
        assertEquals(Notification.GROUP_ALERT_CHILDREN, shown().single { it.tag == "101" }.notification.groupAlertBehavior)
    }

    @Test
    fun `shows nothing while the app is on the screen, but counts it as seen`() {
        check(entry("1"))
        showApp(true)
        check(entry("2", 2), entry("1"))
        showApp(false)
        check()
        assertEquals(emptyList<Any>(), shown())
        check(entry("3", 3), entry("2", 2), entry("1"))
        assertEquals(setOf("3"), shownIds())
    }

    @Test
    fun `says once that the session ended`() {
        check(entry("1"))
        answer(TestServer.Page(status = 401))
        check()
        assertEquals(listOf("You were signed out"), titles())
        val requests = server.requests.size

        notifications.cancelAll()
        check()
        assertEquals(emptyList<Any>(), shown())
        assertEquals("and does not ask again", requests, server.requests.size)

        signIn("second")
        check(entry("2", 2), entry("1"))
        assertEquals("a new session starts anew", emptyList<Any>(), shown())
        check(entry("3", 3), entry("2", 2), entry("1"))
        assertEquals(setOf("3"), shownIds())
    }

    @Test
    fun `says so too if the cookie is gone because its time was over`() {
        check(entry("1"))
        val memory = app.getSharedPreferences("inbox", 0)
        memory.edit().putLong("since", System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000).apply()
        CookieManager.getInstance().removeAllCookies(null)
        check()
        assertEquals(listOf("You were signed out"), titles())
        notifications.cancelAll()
        check()
        assertEquals(emptyList<Any>(), shown())
    }

    @Test
    fun `starts anew in another workspace, whose inbox is another`() {
        check(entry("1", 1))
        check(entry("2", 2), entry("1", 1))
        val memory = app.getSharedPreferences("inbox", 0)
        memory.edit().putLong("since", 5).apply()

        openWorkspace("two")
        check(entry("12", 12), entry("11", 11))
        assertEquals("all of it was there before", emptyList<Any>(), shown())
        assertEquals("the session is still the same", 5, memory.getLong("since", 0))
        check(entry("13", 13), entry("12", 12), entry("11", 11))
        assertEquals(setOf("13"), shownIds())

        openWorkspace("one")
        check(entry("3", 3), entry("2", 2), entry("1", 1))
        assertEquals(emptyList<Any>(), shown())
    }

    @Test
    fun `asks again once a proxy that refused has let people in`() {
        CookieManager.getInstance().setCookie(server.address, "proxy=old")
        check(entry("1"))
        answer(TestServer.Page(status = 401))
        check()
        assertEquals(listOf("You were signed out"), titles())

        // Sprout's own session was never over.
        CookieManager.getInstance().setCookie(server.address, "proxy=new")
        check(entry("1"))
        check(entry("2", 2), entry("1"))
        assertEquals(setOf("2"), shownIds())
    }

    @Test
    fun `is quiet after someone signed out`() {
        check(entry("0"))
        check(entry("1", 1), entry("0"))
        CookieManager.getInstance().removeAllCookies(null)
        val requests = server.requests.size
        check()
        assertEquals(emptyList<Any>(), shown())
        assertEquals(requests, server.requests.size)
    }

    @Test
    fun `does nothing if the answer is odd`() {
        check(entry("0"))
        check(entry("1", 1), entry("0"))
        val pages = listOf(
            TestServer.Page("<!doctype html>"),
            TestServer.Page("""{"error": {"code": "x"}}"""),
            TestServer.Page(status = 500),
            TestServer.Page("[" + " ".repeat(3 * 1024 * 1024) + "]"),
        )
        for (page in pages) {
            answer(page)
            check()
            assertEquals(setOf("1"), shownIds())
        }
        server.close()
        check()
        assertEquals(setOf("1"), shownIds())
    }

    @Test
    fun `sends the session to its own server only`() {
        TestServer().use { other ->
            other.pages["/"] = TestServer.Page("[]")
            answer(TestServer.Page(status = 302, headers = "Location: ${other.address}/\r\n"))
            check()
            assertEquals(2, server.requests.size)
            assertTrue(server.requests.all { request -> request.any { it.equals("Cookie: sprout_session=first", ignoreCase = true) } })
            assertEquals(emptyList<Any>(), other.requests)
        }
    }

    @Test
    fun `can be stopped while the server says nothing`() {
        check(entry("0"))
        server.isStuck = true
        val requests = server.requests.size
        val fetcher = Fetcher()
        val running = thread { InboxCheck(app, fetcher).run() }
        while (server.requests.size == requests) Thread.sleep(5)
        fetcher.stop()
        running.join(5_000)
        assertFalse(running.isAlive)
    }

    @Test
    fun `is scheduled once, and forgets everything when cancelled`() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        InboxJob.schedule(app)
        val job = scheduler.allPendingJobs.single()
        assertEquals(15 * 60 * 1000L, job.intervalMillis)
        assertNotNull(job.requiredNetwork)
        assertTrue(job.isPersisted)
        InboxJob.schedule(app)
        assertSame(job, scheduler.allPendingJobs.single())
        assertNotNull(notifications.getNotificationChannel("inbox"))

        check(entry("0"))
        check(entry("1", 1), entry("0"))
        InboxJob.cancel(app)
        assertEquals(emptyList<Any>(), scheduler.allPendingJobs)
        assertEquals(emptyList<Any>(), shown())
        assertNull(app.getSharedPreferences("inbox", 0).getString("session", null))
    }
}

/** For Android's own answer to whether people see the app. */
fun showApp(isOnScreen: Boolean) {
    val process = RunningAppProcessInfo().apply {
        pid = android.os.Process.myPid()
        importance = if (isOnScreen) RunningAppProcessInfo.IMPORTANCE_FOREGROUND else RunningAppProcessInfo.IMPORTANCE_SERVICE
    }
    shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.app.ActivityManager::class.java)).setProcesses(listOf(process))
}
