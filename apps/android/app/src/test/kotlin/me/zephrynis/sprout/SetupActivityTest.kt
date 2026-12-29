package me.zephrynis.sprout

import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
class SetupActivityTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var activity: SetupActivity
    private val connect get() = activity.findViewById<Button>(R.id.connect)

    @Before
    fun setUp() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setCookie("https://old.example.com", "sprout_session=secret")
    }

    private fun start() {
        activity = Robolectric.buildActivity(SetupActivity::class.java).setup().get()
    }

    /** Types an address, presses Go on the keyboard, and waits for what comes of it. */
    private fun enter(address: String) {
        val field = activity.findViewById<EditText>(R.id.address)
        field.setText(address)
        field.onEditorAction(EditorInfo.IME_ACTION_GO)
        val looper = shadowOf(Looper.getMainLooper())
        repeat(500) {
            looper.idle()
            if (connect.isEnabled) return
            Thread.sleep(10)
        }
        throw AssertionError("still checking")
    }

    private fun message(): String? =
        activity.findViewById<TextView>(R.id.message).run { if (visibility == View.VISIBLE) text.toString() else null }

    private fun opened(): Intent? = shadowOf(activity).nextStartedActivity

    @Test
    fun `warns of plain http, and only then connects`() = LocalServer.sprout().use { server ->
        start()
        enter(server.host)
        assertNull(message())
        assertNull(Server.address(app))
        assertNull(opened())

        val warning = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(shadowOf(warning).message.contains("127.0.0.1"))
        warning.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("http://${server.host}", Server.address(app))
        val main = opened()!!
        assertEquals(MainActivity::class.java.name, main.component!!.className)
        assertTrue(main.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
    }

    @Test
    fun `says what is wrong with an address`() {
        start()
        enter("not an address")
        assertEquals(activity.getString(R.string.not_an_address), message())
        LocalServer { LocalServer.ok("hello") }.use { enter(it.host) }
        assertEquals(activity.getString(R.string.not_sprout), message())
        enter(LocalServer.sprout().apply { close() }.host)
        assertEquals(activity.getString(R.string.unreachable), message())
        assertNull(Server.address(app))
    }

    @Test
    fun `is the settings once there is a server`() {
        start()
        assertEquals(View.GONE, activity.findViewById<View>(R.id.version).visibility)
        Server.remember(app, "https://old.example.com")
        start()
        assertEquals("https://old.example.com", activity.findViewById<EditText>(R.id.address).text.toString())
        assertEquals("Version ${BuildConfig.VERSION_NAME}", activity.findViewById<TextView>(R.id.version).text.toString())
        val update = if (UpdateJob.isOn) View.VISIBLE else View.GONE
        assertEquals(update, activity.findViewById<View>(R.id.update).visibility)
    }

    @Test
    fun `another server signs people out, the same one does not`() = LocalServer.sprout().use { server ->
        Server.remember(app, "https://old.example.com")
        start()
        enter("nothing.invalid")
        assertEquals("only once the new one is there", "https://old.example.com", Server.address(app))
        assertTrue(CookieManager.getInstance().hasCookies())

        for (keeps in listOf(false, true)) {
            enter(server.host)
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("http://${server.host}", Server.address(app))
            assertEquals(keeps, CookieManager.getInstance().hasCookies())
            CookieManager.getInstance().setCookie("http://${server.host}", "sprout_session=new")
        }
    }

    @Test
    fun `cannot be pressed twice while it looks`() {
        start()
        activity.findViewById<EditText>(R.id.address).setText("nothing.invalid")
        connect.performClick()
        assertFalse(connect.isEnabled)
        assertEquals(activity.getString(R.string.connecting), connect.text.toString())
    }
}
