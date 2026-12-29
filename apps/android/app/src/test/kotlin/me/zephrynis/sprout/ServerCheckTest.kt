package me.zephrynis.sprout

import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerCheckTest {
    @Test
    fun `finds Sprout, over plain http if it has no https`() = LocalServer.sprout().use {
        assertEquals(Found.Sprout("http://${it.host}"), findSprout(it.host))
        assertEquals(Found.Sprout("http://${it.host}"), findSprout("http://${it.host}/issues/ENG-1"))
        assertEquals(Found.Silence, findSprout("https://${it.host}"))
    }

    @Test
    fun `knows what is not Sprout`() {
        for (answer in listOf(LocalServer.ok("<!doctype html>"), LocalServer.ok("""{"ok":false}"""), LocalServer.ok(""), "HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n")) {
            LocalServer { answer }.use { assertEquals(answer, Found.Other, findSprout(it.host)) }
        }
    }

    @Test
    fun `follows redirects to where Sprout answers itself`() = LocalServer.sprout().use { sprout ->
        LocalServer { LocalServer.redirect("http://${sprout.host}/") }.use {
            assertEquals(Found.Sprout("http://${sprout.host}"), findSprout(it.host))
        }
    }

    @Test
    fun `does not follow redirects to anything else`() = LocalServer { LocalServer.ok("hello") }.use { other ->
        for (target in listOf("http://${other.host}/api/health", "/login", "intent://sprout", "file:///etc/hosts", "mailto:a@example.org")) {
            LocalServer { LocalServer.redirect(target) }.use { assertEquals(target, Found.Other, findSprout(it.host)) }
        }
    }

    @Test
    fun `gives up on redirects without an end`() {
        lateinit var second: LocalServer
        LocalServer { LocalServer.redirect("http://${second.host}/") }.use { first ->
            second = LocalServer { LocalServer.redirect("http://${first.host}/") }
            second.use { assertEquals(Found.Other, findSprout(first.host)) }
        }
    }

    @Test
    fun `notices when nothing is there`() {
        val gone = LocalServer.sprout().apply { close() }
        assertEquals(Found.Silence, findSprout(gone.host))
        assertEquals(Found.Silence, findSprout("not an address"))
    }

    @Test
    fun `tells a certificate that is not trusted from a server without https`() {
        assertTrue(isDistrust(SSLHandshakeException("no").apply { initCause(CertificateException()) }))
        assertFalse(isDistrust(SSLException("Unable to parse TLS packet header")))
        assertFalse(isDistrust(IOException("Connection refused")))
    }
}
