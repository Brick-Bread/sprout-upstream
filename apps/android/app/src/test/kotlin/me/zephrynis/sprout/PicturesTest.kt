package me.zephrynis.sprout

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Path
import android.net.Uri
import android.os.Looper
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.ViewGroup
import android.webkit.Refused
import android.webkit.WebResourceRequest
import android.webkit.WebView
import java.io.File
import java.time.Duration
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws the screens as they look on a phone, into `build/pictures`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class PicturesTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun picture(activity: Activity, name: String) {
        val root = activity.window.decorView
        root.dispatchApplyWindowInsets(insets(root.width, root.height))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, root.width, root.height)
        // Where text moves into its place.
        root.viewTreeObserver.dispatchOnPreDraw()
        val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val display = Path().apply {
            addRoundRect(0f, 0f, root.width.toFloat(), root.height.toFloat(), CORNER.toFloat(), CORNER.toFloat(), Path.Direction.CW)
        }
        canvas.drawColor(Color.WHITE)
        canvas.clipPath(display)
        root.draw(canvas)
        val file = File("build/pictures/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A phone with rounded corners, a status bar, and a bar for gestures. */
    private fun insets(width: Int, height: Int) = WindowInsets.Builder()
        .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 150, 0, 0))
        .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 72))
        .apply {
            for ((position, x, y) in listOf(
                Triple(RoundedCorner.POSITION_TOP_LEFT, CORNER, CORNER),
                Triple(RoundedCorner.POSITION_TOP_RIGHT, width - CORNER, CORNER),
                Triple(RoundedCorner.POSITION_BOTTOM_RIGHT, width - CORNER, height - CORNER),
                Triple(RoundedCorner.POSITION_BOTTOM_LEFT, CORNER, height - CORNER),
            )) {
                setRoundedCorner(position, RoundedCorner(position, CORNER, x, y))
            }
        }
        .build()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun open(activity: Class<out Activity>) = Robolectric.buildActivity(activity).setup().get()

    private fun pageOf(activity: Activity) = activity.findViewById<ViewGroup>(R.id.pages).let { frame ->
        List(frame.childCount, frame::getChildAt).filterIsInstance<WebView>().first()
    }

    @Test
    fun setup() = picture(open(SetupActivity::class.java), "setup")

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-xxhdpi", fontScale = 1.5f)
    fun setupInLandscapeWithLargeText() = picture(open(SetupActivity::class.java), "setup-landscape")

    @Test
    fun settings() {
        Server.remember(context, "https://sprout.example.com")
        val activity = open(SetupActivity::class.java)
        activity.findViewById<View>(R.id.update).visibility = View.VISIBLE
        activity.findViewById<View>(R.id.update).performClick()
        picture(activity, "settings")
    }

    @Test
    fun glow() {
        Server.remember(context, "https://sprout.example.com")
        val activity = open(MainActivity::class.java)
        // The first frame starts the clock.
        picture(activity, "glow")
        pass(2200)
        picture(activity, "glow")
    }

    @Test
    fun error() {
        Server.remember(context, "https://sprout.example.com")
        val activity = open(MainActivity::class.java)
        val page = pageOf(activity)
        page.webViewClient.onReceivedError(page, Inbox, Refused())
        pass(1000)
        activity.findViewById<View>(R.id.cover).visibility = View.GONE
        activity.findViewById<View>(R.id.glow).visibility = View.GONE
        picture(activity, "error")
    }

    @Test
    fun signingIn() {
        Server.remember(context, "https://sprout.example.com")
        val activity = open(MainActivity::class.java)
        val page = pageOf(activity)
        page.webViewClient.onPageStarted(page, "https://login.example.org/", null)
        activity.findViewById<View>(R.id.cover).visibility = View.GONE
        activity.findViewById<View>(R.id.glow).visibility = View.GONE
        picture(activity, "signing-in")
        page.webViewClient.onPageStarted(page, "http://sprout.example.com.sign-in.to-your-account.today.evil-host.example.net:8080/", null)
        picture(activity, "signing-in-long")
    }

    private object Inbox : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse("https://sprout.example.com/inbox")
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private companion object {
        const val CORNER = 150
    }
}
