package me.zephrynis.sprout

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Parcel
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.concurrent.thread

/** Shows the server's web app, full screen. */
class MainActivity : Activity() {
    private lateinit var server: String
    private lateinit var frame: ViewGroup
    private lateinit var glow: EdgeGlow
    private lateinit var cover: View
    private val main = Handler(Looper.getMainLooper())

    /** The app, and after it the windows that it opened, which lie on top of it. Not all of them have come up yet. */
    private val pages = mutableListOf<Page>()
    private val shown get() = pages.last { it.isShown }

    private var isVisible = false

    /** Whether Android ended the page while nobody was looking. It is loaded again once somebody does. */
    private var isGone = false

    /** Where the files go that are being chosen. */
    private var chooser: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        server = Server.address(this) ?: run {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        InboxJob.schedule(this)
        UpdateJob.schedule(this)
        addShortcut()

        reachBehindBars()
        setContentView(R.layout.main)
        findViewById<View>(R.id.content).stayClearOfBars()
        frame = findViewById(R.id.pages)
        glow = findViewById(R.id.glow)
        cover = findViewById(R.id.cover)
        findViewById<View>(R.id.close).setOnClickListener { leave() }
        findViewById<View>(R.id.retry).setOnClickListener { shown.retry() }
        findViewById<View>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val page = Page().also { pages += it }
        page.show()
        if (savedInstanceState == null || !page.restore(savedInstanceState)) page.load(pageFor(intent) ?: home())
    }

    /** A notification was opened. Without a page this only brought the app back to the front. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val address = pageFor(intent) ?: return
        pages.drop(1).asReversed().forEach { it.close() }
        shown.load(address)
    }

    private fun home() = Uri.parse("$server/inbox")

    private fun pageFor(intent: Intent) = intent.getStringExtra(PATH)?.let { Links.pageAt(server, it) }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pages.firstOrNull()?.save(outState)
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
        if (isGone) pages.first().retry()
        isGone = false
    }

    override fun onStop() {
        isVisible = false
        // Otherwise a sign-in of the last seconds could be lost.
        CookieManager.getInstance().flush()
        super.onStop()
    }

    override fun onDestroy() {
        chooser?.onReceiveValue(null)
        pages.toList().asReversed().forEach { it.close() }
        waitForNetwork(false)
        super.onDestroy()
    }

    // What is on the screen

    /** Brings everything around the pages in line with the one that is shown. */
    private fun update() {
        val page = shown
        val trouble = page.trouble
        pages.forEach { it.web.visibility = if (it === page && trouble == null) View.VISIBLE else View.INVISIBLE }

        // Follows from the page that is there, not from where it was last sent: what people read in the bar is what
        // they decide by whether to enter a password.
        val isApp = page === pages.first() && page.isOwn
        findViewById<View>(R.id.bar).visibility = if (isApp) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.host).text = page.address?.let(Links::nameOf)

        findViewById<View>(R.id.trouble).visibility = if (trouble == null) View.GONE else View.VISIBLE
        if (trouble != null) {
            findViewById<TextView>(R.id.trouble_title).text = getString(trouble.title, page.address?.host)
            findViewById<TextView>(R.id.trouble_text).setText(trouble.text)
            findViewById<TextView>(R.id.trouble_detail).text = page.detail
        }
        waitForNetwork(trouble != null)

        val isLight = isApp && trouble == null && page.isLight
        findViewById<View>(R.id.content)
            .setBackgroundColor(getColor(if (isLight) R.color.background_light else R.color.background))
        matchBars(isLight)
        listenForBack(canGoBack())
    }

    /** The page is there, or what is wrong is: the loading is over. */
    private fun uncover() {
        glow.end()
        if (cover.visibility == View.VISIBLE) {
            cover.animate().alpha(0f).setDuration(200).withEndAction { cover.visibility = View.GONE }
        }
    }

    // Going back

    private fun canGoBack() = shown !== pages.first() || shown.isCovered || shown.web.canGoBack()

    private fun goBack() {
        val page = shown
        when {
            page.isCovered -> page.stay()
            page.web.canGoBack() -> page.web.goBack()
            else -> page.close()
        }
    }

    /** Back to the app itself, from a window on top of it or from signing in somewhere. */
    private fun leave() {
        val page = shown
        if (page !== pages.first()) return page.close()
        if (page.isCovered) return page.stay()
        val history = page.web.copyBackForwardList()
        val steps = (1..history.currentIndex).firstOrNull {
            Server.owns(server, Uri.parse(history.getItemAtIndex(history.currentIndex - it).url))
        }
        if (steps == null) page.load(home()) else page.web.goBackOrForward(-steps)
    }

    /** An `OnBackInvokedCallback`, which only exists from Android 13 on. */
    private var back: Any? = null

    /**
     * Newer versions of Android ask this instead of [onBackPressed]. Only while there is something to go back to, so
     * that leaving the app looks as it does everywhere.
     */
    private fun listenForBack(isNeeded: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || isNeeded == (back != null)) return
        if (isNeeded) {
            back = OnBackInvokedCallback(::goBack).also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back as OnBackInvokedCallback)
            back = null
        }
    }

    @SuppressLint("GestureBackNavigation") // Only for the versions that do not ask the callback above.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (canGoBack()) goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // When a page cannot be opened

    /** The network that a page could not be opened over. Another one may do better. */
    private var failedOn: Network? = null

    /** When a page last ended by itself. */
    private var goneAt = -CALM_MS
    private var isWaiting = false

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (isWaiting && network != failedOn) shown.retry()
        }
    }

    private fun waitForNetwork(isNeeded: Boolean) {
        if (isNeeded == isWaiting) return
        isWaiting = isNeeded
        val connectivity = getSystemService(ConnectivityManager::class.java)
        if (isNeeded) {
            // Tells of the current network right away, too.
            connectivity.registerDefaultNetworkCallback(networks, main)
        } else {
            connectivity.unregisterNetworkCallback(networks)
        }
    }

    /** Why there is no page. The titles name the host. */
    private enum class Trouble(val title: Int, val text: Int) {
        OFFLINE(R.string.offline_title, R.string.offline_text),
        UNREACHABLE(R.string.unreachable_title, R.string.unreachable_text),
        BROKEN(R.string.broken_title, R.string.broken_text),
        UNTRUSTED(R.string.untrusted_title, R.string.untrusted_text),
        CRASHED(R.string.crashed_title, R.string.crashed_text),
    }

    // Asking for things

    private fun openElsewhere(address: Uri) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, address)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun choose(wanted: WebChromeClient.FileChooserParams, answer: ValueCallback<Array<Uri>>) {
        chooser?.onReceiveValue(null)
        chooser = answer
        try {
            startActivityForResult(chooserFor(wanted), FILES)
        } catch (_: ActivityNotFoundException) {
            onActivityResult(FILES, RESULT_CANCELED, null)
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != FILES) return
        chooser?.onReceiveValue(if (resultCode == RESULT_OK) chosenFrom(data) else null)
        chooser = null
    }

    /** Once, and only when people are signed in: before, there is nothing to notify them of. */
    private fun askAboutNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val preferences = getPreferences(Context.MODE_PRIVATE)
        if (preferences.getBoolean(ASKED, false)) return
        if (CookieManager.getInstance().getCookie(server)?.contains("sprout_session=") != true) return
        preferences.edit().putBoolean(ASKED, true).apply()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    /** The settings, on a long press on the app's icon. Not in a file, which would have to name the application ID. */
    private fun addShortcut() = thread {
        val shortcuts = getSystemService(ShortcutManager::class.java)
        if (shortcuts.dynamicShortcuts.isNotEmpty()) return@thread
        val settings = ShortcutInfo.Builder(this, "settings")
            .setShortLabel(getString(R.string.settings))
            .setIcon(Icon.createWithResource(this, R.drawable.ic_settings))
            .setIntent(Intent(this, SetupActivity::class.java).setAction(Intent.ACTION_VIEW))
            .build()
        shortcuts.setDynamicShortcuts(listOf(settings))
    }

    /** A window of the web app. */
    private inner class Page {
        val web = WebView(this@MainActivity)

        /** False for a new window until it is known whether anything will be in it. */
        var isShown = false
            private set

        /** After that, the web engine may still tell of what was on its way. */
        private val isClosed get() = this !in pages

        /** Where it was last sent. Null for a new window that was not told yet. */
        private var asked: Uri? = null

        /** Where the document is from that is in it. */
        private var at: Uri? = null

        var trouble: Trouble? = null
            private set
        var detail: String? = null
            private set
        var isLight = false
            private set

        /** The address that there was trouble with. */
        private var failedAt: Uri? = null

        /** Whether people are on their way back from signing in. */
        private var isReturning = false

        /** Counts the documents, so that what is found out about one is not taken for the next. */
        private var document = 0L
        private var isDrawn = false

        /** The address of what people see. */
        val address get() = if (trouble == null) at else asked

        /** Also when there is nothing yet, as that is nothing of anyone else's. */
        val isOwn get() = address?.let { Server.owns(server, it) } ?: true

        /** Whether the page before is still there, behind what is said about the one that could not be opened. */
        val isCovered get() = trouble != null && at != null && at != asked && web.url != asked.toString()

        private val giveUp = Runnable {
            // Pages hardly get on while nobody looks, which says nothing about the server.
            if (!isVisible) return@Runnable waitFor(ANSWER_MS)
            web.stopLoading()
            fail(Trouble.UNREACHABLE, null)
        }

        init {
            web.setBackgroundColor(getColor(R.color.background))
            web.webViewClient = Client(this)
            web.webChromeClient = Chrome(this)
            web.setDownloadListener { url, userAgent, disposition, type, _ ->
                download(this@MainActivity, server, url, userAgent, disposition, type)
                // It was a file, so no other page comes.
                if (isShown) stay() else close()
            }
            @Suppress("SetJavaScriptEnabled") // The web app is made of it. It reaches nothing of the app's.
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.allowFileAccess = false
            web.settings.allowContentAccess = false
            web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            web.settings.setSupportMultipleWindows(true)
            // Pages decide how wide they are, pictures fit the screen, and two fingers make either larger.
            web.settings.useWideViewPort = true
            web.settings.loadWithOverviewMode = true
            web.settings.builtInZoomControls = true
            web.settings.displayZoomControls = false
        }

        fun show() {
            if (isShown) return
            isShown = true
            frame.addView(web)
        }

        fun close() {
            pages -= this
            document++
            main.removeCallbacks(giveUp)
            frame.removeView(web)
            // Later, because this may be the answer to something that it is just asking.
            main.post(web::destroy)
            if (isShown && pages.isNotEmpty()) update()
        }

        fun load(address: Uri) {
            asked = address
            failedAt = null
            waitFor(ANSWER_MS)
            glowFor(address)
            web.loadUrl(address.toString())
            update()
        }

        fun retry() = load(asked ?: home())

        /** Gives up on going somewhere, for the page that is still there. */
        fun stay() {
            asked = at
            trouble = null
            update()
        }

        /** A server on a network that the phone is not on may never answer, and the browser waits for minutes. */
        private fun waitFor(patience: Long) {
            main.removeCallbacks(giveUp)
            main.postDelayed(giveUp, patience)
        }

        private fun glowFor(address: Uri) {
            if (this === pages.first() && Server.owns(server, address)) glow.begin()
        }

        fun save(state: Bundle) {
            val history = Bundle()
            web.saveState(history)
            // Android stops an app that has it keep much more than this.
            if (sizeOf(history) < 200_000) state.putBundle(HISTORY, history)
            state.putString(PATH, address?.toString())
        }

        /** Goes back to where it was at [save], which may also be in the middle of signing in. */
        fun restore(state: Bundle): Boolean {
            val last = Uri.parse(state.getString(PATH) ?: return false)
            if (state.getBundle(HISTORY)?.let(web::restoreState) == null) {
                load(last)
            } else {
                asked = last
                waitFor(ANSWER_MS)
                glowFor(last)
                update()
            }
            return true
        }

        /** Whether the page may go to an address itself. If not, that is opened where it belongs. */
        fun mayGo(to: Uri, isRedirect: Boolean): Boolean {
            if (isClosed) return false
            val place = Links.placeOf(server, asked, to, isRedirect)
            if (place == Place.HERE) {
                isReturning = Server.owns(server, to) && (isReturning || asked?.let { !Server.owns(server, it) } == true)
                asked = to
                return true
            }
            if (place == Place.ELSEWHERE) openElsewhere(to)
            // It was only opened for this.
            if (!isShown) close()
            return false
        }

        /** Another document has begun to come in, in place of the one before. */
        fun onDocument(address: Uri) {
            if (isClosed) return
            // Asks for windows that went to an address without asking before.
            if (!isShown && asked == null && !mayGo(address, isRedirect = false)) return web.stopLoading()
            asked = address
            at = address
            document++
            isDrawn = false
            if (address != failedAt) {
                failedAt = null
                trouble = null
                waitFor(DRAW_MS)
                glowFor(address)
                untilDrawn(document)
            }
            if (isReturning) {
                // Going back from the app would otherwise lead into the sign-in again.
                isReturning = false
                web.clearHistory()
            }
            show()
            update()
        }

        /** The address changed without another document, as the web app does it. */
        fun onMoved(address: Uri) {
            if (!isShown || isClosed) return
            asked = address
            at = address
            if (isDrawn) {
                // Whatever else was on its way is not any more, such as when someone went back meanwhile.
                main.removeCallbacks(giveUp)
                if (this === pages.first()) uncover()
                if (isOwn) askAboutNotifications()
            }
            update()
        }

        /** The web app only draws once its script has run, so having loaded the page is not enough. */
        private fun untilDrawn(document: Long) {
            web.evaluateJavascript(HAS_CONTENT) { answer ->
                if (document != this.document || trouble != null) return@evaluateJavascript
                if (answer == "true") {
                    main.removeCallbacks(giveUp)
                    web.postVisualStateCallback(document, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) = onDrawn(requestId)
                    })
                    // That never comes while the page hangs or is covered by a window.
                    main.postDelayed({ onDrawn(document) }, PAINT_MS)
                } else {
                    main.postDelayed({ if (document == this.document) untilDrawn(document) }, 50)
                }
            }
        }

        private fun onDrawn(document: Long) {
            if (document != this.document || isDrawn) return
            isDrawn = true
            if (this === pages.first()) uncover()
            if (!isOwn) return
            askAboutNotifications()
            web.evaluateJavascript("document.documentElement.dataset.theme") {
                isLight = it == "\"light\""
                update()
            }
        }

        fun isAskedFor(address: Uri) = address.host == asked?.host && address.path == asked?.path

        fun fail(trouble: Trouble, detail: String?) {
            if (isClosed) return
            failedOn = getSystemService(ConnectivityManager::class.java).activeNetwork
            this.trouble = if (failedOn == null && trouble == Trouble.UNREACHABLE) Trouble.OFFLINE else trouble
            this.detail = detail
            failedAt = asked
            main.removeCallbacks(giveUp)
            if (this === pages.first()) uncover()
            show()
            update()
        }

        /** Android ended the process that draws the pages, mostly to have its memory. This cannot be used any more. */
        fun onGone() {
            if (isClosed) return
            if (this !== pages.first()) return close()
            val next = Page()
            pages[0] = next
            next.asked = asked
            next.show()
            close()
            when {
                !isVisible -> isGone = true
                isDrawn && SystemClock.elapsedRealtime() - goneAt > CALM_MS -> next.retry()
                // A page that is too much for the phone would end it again and again.
                else -> next.fail(Trouble.CRASHED, null)
            }
            goneAt = SystemClock.elapsedRealtime()
        }
    }

    private inner class Client(private val page: Page) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
            request.isForMainFrame && request.url.scheme != "about" && !page.mayGo(request.url, request.isRedirect)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            webAddress(url)?.let(page::onDocument)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            webAddress(url)?.let(page::onMoved)
        }

        private fun webAddress(url: String) = Uri.parse(url).takeIf { it.scheme == "http" || it.scheme == "https" }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) page.fail(Trouble.UNREACHABLE, error.description?.toString())
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            // Mostly from a proxy whose Sprout is not running. Anything below is for the web app to explain.
            if (request.isForMainFrame && response.statusCode >= 500 && Server.owns(server, request.url)) {
                page.fail(Trouble.BROKEN, "HTTP ${response.statusCode}")
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            // Pictures and the like are only left out.
            val address = Uri.parse(error.url)
            if (page.isAskedFor(address)) page.fail(Trouble.UNTRUSTED, null)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            page.onGone()
            return true
        }
    }

    private inner class Chrome(private val page: Page) : WebChromeClient() {
        /** A link that asks for a new window, or an empty one that the web app only later sends somewhere. */
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            val window = Page().also { pages += it }
            (result.obj as WebView.WebViewTransport).webView = window.web
            result.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            if (page !== pages.first()) page.close()
        }

        override fun onShowFileChooser(
            view: WebView,
            answer: ValueCallback<Array<Uri>>,
            wanted: FileChooserParams,
        ): Boolean {
            choose(wanted, answer)
            return true
        }
    }

    companion object {
        /** Opens the app at a page of the server, such as `/inbox`. */
        fun open(context: Context, path: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(PATH, path)

        private const val PATH = "path"
        private const val HISTORY = "history"
        private const val ASKED = "askedAboutNotifications"
        private const val FILES = 1

        /** How long the server may take to answer, then the page to come up, and then what is in it to be drawn. */
        private const val ANSWER_MS = 20_000L
        private const val DRAW_MS = 60_000L
        private const val PAINT_MS = 3_000L

        /** A page that ends again sooner than this is not opened again by itself. */
        private const val CALM_MS = 60_000L

        /** Whether there is anything to see. Pages of others do not have the web app's `root`. */
        private const val HAS_CONTENT = "document.readyState !== 'loading' && " +
            "document.getElementById('root')?.innerText.trim() !== ''"

        private fun sizeOf(bundle: Bundle): Int {
            val parcel = Parcel.obtain()
            parcel.writeBundle(bundle)
            return parcel.dataSize().also { parcel.recycle() }
        }
    }
}
