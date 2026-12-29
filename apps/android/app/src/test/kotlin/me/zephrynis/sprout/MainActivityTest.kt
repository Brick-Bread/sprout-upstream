package me.zephrynis.sprout

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.ClipData
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.Refused
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.TextView
import java.time.Duration
import java.util.Date
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowSslErrorHandler
import org.robolectric.shadows.ShadowWebView

/** There is no web engine in these tests. They tell the app what it would, in the order that it would. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [MainActivityTest.DrawingWebView::class])
class MainActivityTest {
    /** Draws right away what it is asked to, unless it hangs. */
    @Implements(WebView::class)
    class DrawingWebView : ShadowWebView() {
        @Implementation
        @Suppress("unused") // It stands in for the method of this name.
        fun postVisualStateCallback(requestId: Long, callback: WebView.VisualStateCallback) {
            if (!hangs) callback.onComplete(requestId)
        }

        companion object {
            var hangs = false
        }
    }

    private val server = "https://sprout.example.com"
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()

    /** The pages on the screen, lowest first. */
    private val pages: List<WebView>
        get() = activity.findViewById<ViewGroup>(R.id.pages).let { frame ->
            List(frame.childCount, frame::getChildAt).filterIsInstance<WebView>()
        }
    private val page get() = pages.first()

    @Before
    fun setUp() {
        Server.remember(app, server)
        DrawingWebView.hangs = false
        // As it is on a phone.
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().removeAllCookies(null)
    }

    private fun start(path: String? = null) {
        val intent = if (path == null) Intent(app, MainActivity::class.java) else MainActivity.open(app, path)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        come(page, shadowOf(page).lastLoadedUrl)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun request(url: String, isRedirect: Boolean = false, isMainFrame: Boolean = true) = object : WebResourceRequest {
        override fun getUrl() = Uri.parse(url)
        override fun isForMainFrame() = isMainFrame
        override fun isRedirect() = isRedirect
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    /** A document from this address begins to be shown. */
    private fun come(web: WebView, url: String) {
        web.webViewClient.onPageStarted(web, url, null)
        web.webViewClient.doUpdateVisitedHistory(web, url, false)
    }

    /** The page answers whether there is something to see in it. */
    private fun answer(web: WebView, hasContent: Boolean) {
        shadowOf(web).lastEvaluatedJavascriptCallback.onReceiveValue(hasContent.toString())
    }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** A page leads to an address. Whether the app has it opened there. */
    private fun follow(web: WebView, url: String, isRedirect: Boolean = false): Boolean =
        !web.webViewClient.shouldOverrideUrlLoading(web, request(url, isRedirect)).also { idle() }

    /** A page asks for a new window. */
    private fun open(from: WebView): WebView {
        val transport = from.WebViewTransport()
        val message = Message.obtain(Handler(Looper.getMainLooper())).apply { obj = transport }
        assertTrue(from.webChromeClient!!.onCreateWindow(from, false, true, message))
        return transport.webView!!
    }

    private fun fail(web: WebView, url: String) =
        web.webViewClient.onReceivedError(web, request(url), Refused())

    private fun isShown(id: Int) = activity.findViewById<View>(id).visibility == View.VISIBLE
    private fun textOf(id: Int) = activity.findViewById<TextView>(id).text.toString()
    private fun press(id: Int) = activity.findViewById<View>(id).performClick().also { idle() }
    private fun openedElsewhere(): String? = shadowOf(activity).nextStartedActivity?.run {
        assertEquals(Intent.ACTION_VIEW, action)
        dataString
    }

    // Opening pages

    @Test
    fun `asks for the server first`() {
        Server.forget(app)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals(SetupActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `opens the inbox, or the page asked for`() {
        start()
        assertEquals("$server/inbox", shadowOf(page).lastLoadedUrl)
        controller.newIntent(MainActivity.open(app, "/issues/ENG-1"))
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
        controller.newIntent(MainActivity.open(app, "//evil.test/"))
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
        start("/issues/ENG-2")
        assertEquals("$server/issues/ENG-2", shadowOf(page).lastLoadedUrl)
        start("//evil.test/")
        assertEquals("$server/inbox", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun `comes back to where people were`() {
        start()
        page.webViewClient.doUpdateVisitedHistory(page, "$server/issues/ENG-1", false)
        val state = Bundle()
        controller.saveInstanceState(state).pause().stop().destroy()
        controller = Robolectric.buildActivity(MainActivity::class.java, MainActivity.open(app, "/issues/ENG-2")).setup(state)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun `has the settings on a long press on its icon`() {
        start()
        val shortcuts = app.getSystemService(ShortcutManager::class.java)
        repeat(200) { if (shortcuts.dynamicShortcuts.isEmpty()) Thread.sleep(10) }
        assertEquals(SetupActivity::class.java.name, shortcuts.dynamicShortcuts.single().intent!!.component!!.className)
    }

    @Test
    fun `pages reach nothing of the app's`() {
        start()
        with(page.settings) {
            assertFalse(allowFileAccess)
            assertFalse(allowContentAccess)
            assertEquals(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW, mixedContentMode)
        }
    }

    // Links

    @Test
    fun `links to elsewhere open there and leave the page alone`() {
        start("/issues/ENG-1")
        assertFalse(follow(page, "https://code.example.org/pull/1"))
        assertEquals("https://code.example.org/pull/1", openedElsewhere())
        assertFalse(follow(page, "intent://scan/#Intent;end"))
        assertNull(openedElsewhere())
        assertTrue(follow(page, "$server/inbox"))
        assertNull(openedElsewhere())
        assertFalse(isShown(R.id.bar))
    }

    @Test
    fun `signing in stays, under a bar that says where, until people are back`() {
        start("/sign-in")
        val start = "$server/api/auth/oidc/work/start"
        assertTrue(follow(page, start))
        assertTrue(follow(page, "https://login.example.org/authorize", isRedirect = true))
        assertFalse("nothing of theirs is there yet", isShown(R.id.bar))
        come(page, "https://login.example.org/authorize")
        assertTrue(isShown(R.id.bar))
        assertEquals("login.example.org", textOf(R.id.host))

        assertTrue(follow(page, "https://mfa.example.net/"))
        assertEquals("still there", "login.example.org", textOf(R.id.host))
        come(page, "https://mfa.example.net/")
        assertEquals("mfa.example.net", textOf(R.id.host))

        assertTrue(follow(page, "$server/api/auth/oidc/work/callback?code=1", isRedirect = true))
        assertTrue("their page is still what people see", isShown(R.id.bar))
        assertTrue(follow(page, "$server/inbox", isRedirect = true))
        come(page, "$server/inbox")
        assertFalse(isShown(R.id.bar))
        assertNull(openedElsewhere())
        // From here on, links lead out of the app again.
        assertFalse(follow(page, "https://login.example.org/"))
    }

    @Test
    fun `the bar also shows for pages that came without asking, such as from a form`() {
        start("/admin/integrations")
        come(page, "https://code.example.org/settings/apps/new")
        assertTrue(isShown(R.id.bar))
        assertEquals("code.example.org", textOf(R.id.host))
    }

    @Test
    fun `the bar leads back to Sprout`() {
        start("/sign-in")
        val shadow = shadowOf(page)
        shadow.pushEntryToHistory("$server/sign-in")
        shadow.pushEntryToHistory("https://login.example.org/authorize")
        shadow.pushEntryToHistory("https://login.example.org/password")
        come(page, "https://login.example.org/password")
        press(R.id.close)
        assertEquals("$server/sign-in", page.copyBackForwardList().currentItem!!.url)
    }

    // New windows

    @Test
    fun `links that ask for a new window open elsewhere, without one`() {
        start("/issues/ENG-1")
        val window = open(page)
        assertFalse(follow(window, "https://code.example.org/pull/1"))
        assertEquals("https://code.example.org/pull/1", openedElsewhere())
        assertTrue(shadowOf(window).wasDestroyCalled())
        assertEquals(1, pages.size)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun `a window that goes somewhere without asking is caught too`() {
        start("/issues/ENG-1")
        val window = open(page)
        come(window, "https://code.example.org/pull/1")
        idle()
        assertEquals("https://code.example.org/pull/1", openedElsewhere())
        assertTrue(shadowOf(window).wasDestroyCalled())
        assertEquals(1, pages.size)
    }

    @Test
    fun `an empty window waits unseen until it is sent somewhere`() {
        start("/issues/ENG-1")
        answer(page, hasContent = true)
        val window = open(page)
        // The web app writes a line into it, and only seconds later knows the address.
        window.webViewClient.onPageStarted(window, "about:blank", null)
        window.webViewClient.doUpdateVisitedHistory(window, "about:blank", false)
        pass(90)
        assertEquals(1, pages.size)
        assertFalse(isShown(R.id.bar))
        assertFalse(isShown(R.id.trouble))
        assertFalse(shadowOf(window).wasDestroyCalled())
        assertNull(openedElsewhere())

        assertFalse(follow(window, "https://tool.example.org/session/1"))
        assertEquals("https://tool.example.org/session/1", openedElsewhere())
        assertTrue(shadowOf(window).wasDestroyCalled())
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
        assertFalse(shadowOf(page).wasDestroyCalled())
    }

    @Test
    fun `an empty window may also be closed again`() {
        start("/issues/ENG-1")
        val window = open(page)
        window.webChromeClient!!.onCloseWindow(window)
        idle()
        assertTrue(shadowOf(window).wasDestroyCalled())
        assertEquals(1, pages.size)
        assertNull(openedElsewhere())
    }

    @Test
    fun `the server's own pages lie on top, with the page still below`() {
        start("/issues/ENG-1")
        val window = open(page)
        assertTrue(follow(window, "$server/api/issues/ENG-1/attachments/1"))
        assertEquals("only once there is something in it", 1, pages.size)
        come(window, "$server/api/issues/ENG-1/attachments/1")
        assertEquals(listOf(page, window), pages)
        assertTrue(isShown(R.id.bar))
        assertEquals("sprout.example.com", textOf(R.id.host))

        press(R.id.close)
        assertEquals(1, pages.size)
        assertFalse(isShown(R.id.bar))
        assertEquals(View.VISIBLE, page.visibility)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun `an attachment that is kept in a bucket opens elsewhere`() {
        start("/issues/ENG-1")
        val window = open(page)
        assertTrue(follow(window, "$server/api/issues/ENG-1/attachments/1"))
        assertFalse(follow(window, "https://bucket.example.net/1?signature=2", isRedirect = true))
        assertEquals("https://bucket.example.net/1?signature=2", openedElsewhere())
        assertEquals(1, pages.size)
    }

    @Test
    fun `a notification closes the windows on top`() {
        start("/issues/ENG-1")
        val window = open(page)
        follow(window, "$server/issues/ENG-3")
        come(window, "$server/issues/ENG-3")
        controller.newIntent(MainActivity.open(app, "/issues/ENG-2"))
        assertEquals(1, pages.size)
        assertEquals("$server/issues/ENG-2", shadowOf(page).lastLoadedUrl)
    }

    // Files

    private fun downloads() = shadowOf(app.getSystemService(DownloadManager::class.java))

    @Test
    fun `downloads the server's files with the session, and those of others without`() {
        CookieManager.getInstance().setCookie(server, "sprout_session=secret")
        CookieManager.getInstance().setCookie("https://files.example.org", "other=1")
        start("/issues/ENG-1")
        val window = open(page)
        val address = "$server/api/issues/ENG-1/attachments/1"
        follow(window, address)
        shadowOf(window).downloadListener
            .onDownloadStart(address, "agent", "attachment;filename*=UTF-8''Plan%20%231.pdf", "application/octet-stream", 5)
        idle()
        assertTrue("it was only opened for this", shadowOf(window).wasDestroyCalled())
        assertEquals(1, pages.size)

        val listener = shadowOf(page).downloadListener
        listener.onDownloadStart("https://files.example.org/a.zip", "agent", null, "application/zip", 5)
        listener.onDownloadStart("blob:https://files.example.org/1", "agent", null, "application/zip", 5)
        assertEquals(2, downloads().requestCount)
        val own = shadowOf(downloads().getRequest(0))
        assertEquals("sprout_session=secret", own.requestHeaders.single { it.first == "Cookie" }.second)
        assertEquals("Plan #1.pdf", own.title)
        assertEquals("Plan #1.pdf", own.destination.lastPathSegment)
        assertTrue(shadowOf(downloads().getRequest(1)).requestHeaders.none { it.first == "Cookie" })
    }

    private fun choose(result: Int, data: Intent?): Array<Uri>? {
        var chosen: Array<Uri>? = arrayOf(Uri.parse("content://never/told"))
        val wanted = object : WebChromeClient.FileChooserParams() {
            override fun getMode() = MODE_OPEN_MULTIPLE
            override fun getAcceptTypes() = arrayOf("image/png", "image/jpeg")
            override fun isCaptureEnabled() = false
            override fun getTitle() = null
            override fun getFilenameHint() = null
            override fun createIntent() = Intent()
        }
        assertTrue(page.webChromeClient!!.onShowFileChooser(page, ValueCallback { chosen = it }, wanted))
        val asked = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_GET_CONTENT, asked.intent.action)
        assertTrue(asked.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertArrayEquals(wanted.acceptTypes, asked.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        shadowOf(activity).receiveResult(asked.intent, result, data)
        return chosen
    }

    @Test
    fun `hands over the files that people choose, and nothing of the app's own`() {
        start()
        val (one, two) = Uri.parse("content://photos/1") to Uri.parse("content://photos/2")
        assertArrayEquals(arrayOf(one), choose(Activity.RESULT_OK, Intent().setData(one)))
        val several = ClipData.newRawUri("", one).apply { addItem(ClipData.Item(two)) }
        assertArrayEquals(arrayOf(one, two), choose(Activity.RESULT_OK, Intent().apply { clipData = several }))
        assertNull(choose(Activity.RESULT_CANCELED, null))
        assertNull(choose(Activity.RESULT_OK, Intent().setData(Uri.parse("file:///data/data/app/cookies"))))
    }

    // Trouble

    @Test
    fun `says what is wrong and tries again`() {
        start("/issues/ENG-1")
        fail(page, "$server/issues/ENG-1")
        assertTrue(isShown(R.id.trouble))
        assertEquals("sprout.example.com cannot be reached", textOf(R.id.trouble_title))
        press(R.id.settings)
        assertEquals(SetupActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)

        press(R.id.retry)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
        come(page, "$server/issues/ENG-1")
        assertFalse(isShown(R.id.trouble))
    }

    @Test
    fun `tries again on another network, but not on the one that failed`() {
        start("/issues/ENG-1")
        page.webViewClient.doUpdateVisitedHistory(page, "$server/issues/ENG-2", false)
        fail(page, "$server/issues/ENG-2")
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val callback = shadowOf(connectivity).networkCallbacks.single()
        callback.onAvailable(connectivity.activeNetwork!!)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
        callback.onAvailable(ShadowNetwork.newInstance(77))
        assertEquals("$server/issues/ENG-2", shadowOf(page).lastLoadedUrl)
        come(page, "$server/issues/ENG-2")
        assertTrue(shadowOf(connectivity).networkCallbacks.isEmpty())
    }

    @Test
    fun `gives up on a server that never answers`() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        pass(19)
        assertFalse(isShown(R.id.trouble))
        pass(2)
        assertTrue(isShown(R.id.trouble))
    }

    @Test
    fun `an empty answer of a proxy is trouble too, one of the web app is not`() {
        start()
        val answer = { status: Int -> WebResourceResponse("text/html", "utf-8", status, "x", emptyMap(), null) }
        page.webViewClient.onReceivedHttpError(page, request("$server/inbox"), answer(404))
        assertFalse(isShown(R.id.trouble))
        page.webViewClient.onReceivedHttpError(page, request("$server/logo.png", isMainFrame = false), answer(502))
        assertFalse(isShown(R.id.trouble))
        page.webViewClient.onReceivedHttpError(page, request("$server/inbox"), answer(502))
        // What the proxy sent along still comes in, below.
        come(page, "$server/inbox")
        assertTrue(isShown(R.id.trouble))
        assertEquals("HTTP 502", textOf(R.id.trouble_detail))
    }

    @Test
    fun `never accepts a certificate that Android does not trust`() {
        start()
        val certificate = SslCertificate("a", "b", Date(), Date())
        for ((url, isTrouble) in listOf("$server/logo.png" to false, "$server/inbox" to true)) {
            val handler = Shadow.newInstanceOf(android.webkit.SslErrorHandler::class.java)
            page.webViewClient.onReceivedSslError(page, handler, SslError(SslError.SSL_UNTRUSTED, certificate, url))
            val answer = Shadow.extract<ShadowSslErrorHandler>(handler)
            assertTrue(answer.wasCancelCalled())
            assertFalse(answer.wasProceedCalled())
            assertEquals(isTrouble, isShown(R.id.trouble))
        }
        assertEquals("sprout.example.com cannot be trusted", textOf(R.id.trouble_title))
    }

    /** Android ends the process behind a page. */
    private fun end(web: WebView) {
        val detail = object : RenderProcessGoneDetail() {
            override fun didCrash() = false
            override fun rendererPriorityAtExit() = 0
        }
        assertTrue(web.webViewClient.onRenderProcessGone(web, detail))
        idle()
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertNotSame(web, page)
        assertEquals(1, pages.size)
    }

    @Test
    fun `does not run out of patience while nobody looks`() {
        start("/issues/ENG-1")
        controller.pause().stop()
        pass(seconds = 300)
        controller.start().resume()
        assertFalse(isShown(R.id.trouble))
        pass(seconds = 30)
        assertTrue(isShown(R.id.trouble))
    }

    @Test
    fun `makes a new page when Android ended the one there was`() {
        start("/issues/ENG-1")
        answer(page, hasContent = true)
        end(page)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
        // This one has not drawn anything yet, so another try would likely end the same way.
        end(page)
        assertNull(shadowOf(page).lastLoadedUrl)
        assertTrue(isShown(R.id.trouble))
        press(R.id.retry)
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun `does not open a page again and again that ends each time`() {
        start("/issues/ENG-1")
        answer(page, hasContent = true)
        end(page)
        come(page, "$server/issues/ENG-1")
        answer(page, hasContent = true)
        end(page)
        assertNull(shadowOf(page).lastLoadedUrl)
        assertEquals("The page stopped working", textOf(R.id.trouble_title))
    }

    @Test
    fun `waits with that until somebody looks`() {
        start("/issues/ENG-1")
        controller.pause().stop()
        end(page)
        assertNull(shadowOf(page).lastLoadedUrl)
        assertFalse(isShown(R.id.trouble))
        controller.start().resume()
        assertEquals("$server/issues/ENG-1", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun `what a page still says after the app was closed changes nothing`() {
        start("/issues/ENG-1")
        val last = page
        controller.pause().stop().destroy()
        // These were on their way already. The page itself only goes after them.
        come(last, "$server/issues/ENG-2")
        fail(last, "$server/issues/ENG-2")
        assertFalse(follow(last, "https://code.example.org/pull/1"))
        assertNull(openedElsewhere())
        assertTrue(shadowOf(app.getSystemService(ConnectivityManager::class.java)).networkCallbacks.isEmpty())
        assertTrue(shadowOf(last).wasDestroyCalled())
    }

    // Going back

    @Suppress("DEPRECATION")
    private fun goBack() = activity.onBackPressed().also { idle() }

    @Test
    fun `goes back in the page, then out of the app`() {
        start("/issues/ENG-1")
        shadowOf(page).pushEntryToHistory("$server/issues/ENG-1")
        shadowOf(page).pushEntryToHistory("$server/issues/ENG-2")
        goBack()
        assertEquals("$server/issues/ENG-1", page.copyBackForwardList().currentItem!!.url)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun `closes a window on top before anything else`() {
        start("/issues/ENG-1")
        val window = open(page)
        follow(window, "$server/issues/ENG-3")
        come(window, "$server/issues/ENG-3")
        goBack()
        assertEquals(1, pages.size)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun `uncovers the page that is still there behind trouble with another`() {
        start("/sign-in")
        follow(page, "$server/api/auth/oidc/work/start")
        fail(page, "$server/api/auth/oidc/work/start")
        assertTrue(isShown(R.id.trouble))
        goBack()
        assertFalse(isShown(R.id.trouble))
        assertFalse(isShown(R.id.bar))
        assertFalse(activity.isFinishing)
    }

    // Loading

    private val glow get() = activity.findViewById<EdgeGlow>(R.id.glow)

    /** Nothing is drawn by itself here, and the glow lives from frame to frame. */
    private fun watchGlow(seconds: Int) = repeat(10 * seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        if (glow.visibility == View.VISIBLE) glow.draw(Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
    }

    @Test
    fun `glows until the web app has something to show`() {
        start()
        assertEquals(View.VISIBLE, glow.visibility)
        repeat(3) {
            answer(page, hasContent = false)
            watchGlow(seconds = 2)
            assertTrue(isShown(R.id.cover))
            assertEquals(1f, glow.brightness)
        }
        answer(page, hasContent = true)
        watchGlow(seconds = 2)
        assertFalse(isShown(R.id.cover))
        assertEquals(View.GONE, glow.visibility)

        // Moving around in the web app is not loading.
        page.webViewClient.doUpdateVisitedHistory(page, "$server/issues/ENG-1", false)
        assertEquals(View.GONE, glow.visibility)
        come(page, "$server/issues/ENG-1")
        assertEquals("reloading it is", View.VISIBLE, glow.visibility)
    }

    @Test
    fun `the glow ends on trouble too`() {
        start()
        fail(page, "$server/inbox")
        watchGlow(seconds = 2)
        assertFalse(isShown(R.id.cover))
        assertEquals(View.GONE, glow.visibility)
    }

    @Test
    fun `the glow ends if the page is never drawn, as when it hangs or another window covers it`() {
        DrawingWebView.hangs = true
        start()
        answer(page, hasContent = true)
        watchGlow(seconds = 5)
        assertFalse(isShown(R.id.cover))
        assertFalse(isShown(R.id.trouble))
        assertEquals(View.GONE, glow.visibility)
    }

    @Test
    fun `asks about notifications once people are signed in, and only then`() {
        start("/sign-in")
        answer(page, hasContent = true)
        page.webViewClient.doUpdateVisitedHistory(page, "$server/sign-up", false)
        assertNull(shadowOf(activity).lastRequestedPermission)
        CookieManager.getInstance().setCookie(server, "sprout_session=secret")
        page.webViewClient.doUpdateVisitedHistory(page, "$server/inbox", false)
        assertArrayEquals(arrayOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(activity).lastRequestedPermission.requestedPermissions)
    }
}
