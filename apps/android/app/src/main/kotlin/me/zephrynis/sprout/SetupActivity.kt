package me.zephrynis.sprout

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import kotlin.concurrent.thread

/** Asks for the server's address. Later these are the app's settings. */
class SetupActivity : Activity() {
    private lateinit var address: EditText
    private lateinit var connect: Button
    private lateinit var message: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reachBehindBars()
        setContentView(R.layout.setup)
        findViewById<View>(R.id.content).stayClearOfBars()
        address = findViewById(R.id.address)
        connect = findViewById(R.id.connect)
        message = findViewById(R.id.message)

        connect.setOnClickListener { check() }
        address.setOnEditorActionListener { _, _, _ ->
            if (connect.isEnabled) check()
            true
        }

        val server = Server.address(this)
        setTitle(if (server == null) R.string.setup_title else R.string.settings)
        findViewById<TextView>(R.id.title).text = title
        findViewById<TextView>(R.id.text).setText(if (server == null) R.string.setup_text else R.string.settings_text)
        if (server == null) {
            address.requestFocus()
        } else {
            if (savedInstanceState == null) address.setText(server)
            findViewById<TextView>(R.id.version).apply {
                text = getString(R.string.version, BuildConfig.VERSION_NAME)
                visibility = View.VISIBLE
            }
            findViewById<View>(R.id.update).apply {
                if (UpdateJob.isOn) visibility = View.VISIBLE
                setOnClickListener {
                    UpdateJob.checkNow(this@SetupActivity)
                    say(R.string.checking_for_updates)
                }
            }
        }
    }

    private fun check() {
        val typed = address.text.toString()
        if (Server.candidates(typed).isEmpty()) return say(R.string.not_an_address, isWrong = true)
        message.visibility = View.GONE
        setChecking(true)
        thread {
            val found = findSprout(typed)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                setChecking(false)
                when (found) {
                    is Found.Sprout -> if (found.address.startsWith("http:")) warn(found.address) else open(found.address)
                    Found.Other -> say(R.string.not_sprout, isWrong = true)
                    Found.Untrusted -> say(R.string.untrusted, isWrong = true)
                    Found.Silence -> say(R.string.unreachable, isWrong = true)
                }
            }
        }
    }

    private fun setChecking(isChecking: Boolean) {
        connect.isEnabled = !isChecking
        connect.setText(if (isChecking) R.string.connecting else R.string.connect)
    }

    private fun say(text: Int, isWrong: Boolean = false) {
        message.setText(text)
        message.setTextColor(getColor(if (isWrong) R.color.danger else R.color.muted))
        message.visibility = View.VISIBLE
    }

    /** For a server without https, which is not wrong as such, but has to be known. */
    private fun warn(found: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.plain_title)
            .setMessage(getString(R.string.plain_text, Uri.parse(found).host))
            .setPositiveButton(R.string.connect) { _, _ -> open(found) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun open(found: String) {
        if (found != Server.address(this)) {
            InboxJob.cancel(this)
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
            Server.forget(this)
            Server.remember(this, found)
        }
        // From the start: what is open is still for the server before, or could not be loaded.
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }
}
