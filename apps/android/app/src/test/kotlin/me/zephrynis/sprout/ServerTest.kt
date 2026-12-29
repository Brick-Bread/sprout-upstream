package me.zephrynis.sprout

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerTest {
    @Test
    fun `reads what people type as an address`() {
        assertEquals(listOf("https://sprout.example.com", "http://sprout.example.com"), Server.candidates(" sprout.example.com "))
        assertEquals(listOf("https://10.0.0.5:3000", "http://10.0.0.5:3000"), Server.candidates("10.0.0.5:3000"))
        assertEquals(listOf("https://sprout.example.com"), Server.candidates("HTTPS://Sprout.example.com:443/issues?x=1"))
        assertEquals(emptyList<String>(), Server.candidates(""))
        assertEquals(emptyList<String>(), Server.candidates("not an address"))
        assertEquals(emptyList<String>(), Server.candidates("file:///etc/hosts"))
    }

    @Test
    fun `writes hosts with other letters as the web engine does`() {
        val address = Server.candidates("https://Bücher.example").single()
        assertEquals("https://xn--bcher-kva.example", address)
        assertTrue(Server.owns(address, Uri.parse("https://xn--bcher-kva.example/inbox")))
        assertEquals("http://[::1]:3000", Server.candidates("http://[::1]:3000").single())
        assertEquals("http://my_server:3000", Server.candidates("http://my_server:3000").single())
        assertEquals(emptyList<String>(), Server.candidates("ü".repeat(70) + ".example"))
    }

    @Test
    fun `knows the server's own pages`() {
        val address = "https://sprout.example.com"
        assertTrue(Server.owns(address, Uri.parse("https://sprout.example.com:443/inbox")))
        assertFalse(Server.owns(address, Uri.parse("http://sprout.example.com/inbox")))
        assertFalse(Server.owns(address, Uri.parse("https://sprout.example.com.evil.test/inbox")))
        assertFalse(Server.owns(address, Uri.parse("https://sprout.example.com@evil.test/inbox")))
        assertFalse(Server.owns(address, Uri.parse("mailto:someone@sprout.example.com")))
    }
}
