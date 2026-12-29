package me.zephrynis.sprout

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinksTest {
    private val server = "https://sprout.example.com"
    private val page = "$server/issues/ENG-1"

    private fun placeOf(from: String?, to: String, isRedirect: Boolean = false) =
        Links.placeOf(server, from?.let(Uri::parse), Uri.parse(to), isRedirect)

    @Test
    fun `keeps the server's own pages and sends the rest elsewhere`() {
        assertEquals(Place.HERE, placeOf(page, "$server/inbox"))
        assertEquals(Place.HERE, placeOf(null, "$server/api/issues/ENG-1/attachments/1"))
        assertEquals(Place.ELSEWHERE, placeOf(page, "https://code.example.org/pull/1"))
        assertEquals(Place.ELSEWHERE, placeOf(page, "https://sprout.example.com.evil.test/inbox"))
        assertEquals(Place.ELSEWHERE, placeOf(page, "http://sprout.example.com/inbox"))
        assertEquals(Place.ELSEWHERE, placeOf(page, "mailto:someone@example.org"))
    }

    @Test
    fun `opens nothing that could start other parts of an app`() {
        for (address in listOf("intent://scan/#Intent;end", "file:///etc/hosts", "content://a/b", "javascript:1", "tel:1", "market://a")) {
            assertEquals(address, Place.NOWHERE, placeOf(page, address))
            assertEquals(address, Place.NOWHERE, placeOf("https://login.example.org/", address))
        }
    }

    @Test
    fun `stays for signing in until it is over`() {
        val start = "$server/api/auth/oidc/work/start?redirect=%2Finbox"
        assertEquals(Place.HERE, placeOf("$server/sign-in", start))
        assertEquals(Place.HERE, placeOf(start, "https://login.example.org/authorize", isRedirect = true))
        assertEquals(Place.HERE, placeOf("https://login.example.org/authorize", "https://mfa.example.net/"))
        assertEquals(Place.HERE, placeOf("https://mfa.example.net/", "$server/api/auth/oidc/work/callback?code=1", isRedirect = true))
        assertEquals(Place.ELSEWHERE, placeOf("$server/inbox", "https://login.example.org/"))
    }

    @Test
    fun `stays for connections, which the web app starts without a redirect`() {
        val host = "https://code.example.org/login/oauth/authorize?client_id=1&redirect_uri="
        assertEquals(Place.HERE, placeOf(page, host + Uri.encode("$server/api/connect/42/callback")))
        assertEquals(Place.HERE, placeOf(page, host + Uri.encode("$server/api/auth/oidc/work/callback")))
        assertEquals(Place.ELSEWHERE, placeOf(page, host + Uri.encode("$server/inbox")))
        assertEquals(Place.ELSEWHERE, placeOf(page, host + Uri.encode("https://evil.test/api/connect/42/callback")))
        // What people write opens in new windows, and cannot pass for a sign-in there.
        assertEquals(Place.ELSEWHERE, placeOf(null, host + Uri.encode("$server/api/connect/42/callback")))
    }

    @Test
    fun `other redirects of the server do not stay, such as to where attachments are`() {
        val file = "$server/api/issues/ENG-1/attachments/1"
        assertEquals(Place.ELSEWHERE, placeOf(file, "https://bucket.example.net/1?signature=2", isRedirect = true))
    }

    @Test
    fun `paths stay on the server`() {
        assertEquals("$server/issues/ENG-1?a=b#c", Links.pageAt(server, "/issues/ENG-1?a=b#c").toString())
        assertEquals("$server/@evil.test", Links.pageAt(server, "/@evil.test").toString())
        for (path in listOf("", "inbox", "//evil.test", "/\\evil.test", "/\t/evil.test", "\\\\evil.test", "@evil.test", ".evil.test", ":80@evil.test", "https://evil.test")) {
            assertNull(path, Links.pageAt(server, path))
        }
    }

    @Test
    fun `names places by their host`() {
        assertEquals("login.example.org", Links.nameOf(Uri.parse("https://sprout.example.com@login.example.org/a")))
        assertEquals("login.example.org:8080 (http)", Links.nameOf(Uri.parse("http://login.example.org:8080/a")))
    }

    @Test
    fun `saves files under their own name`() {
        val address = "$server/api/issues/ENG-1/attachments/5b0e"
        val name = { sent: String? -> Links.fileName(address, sent, "application/octet-stream") }
        assertEquals("Größe 100% #1.pdf", name("attachment;filename*=UTF-8''Gr%C3%B6%C3%9Fe%20100%25%20%231.pdf"))
        assertEquals("notes.bin", name("attachment; filename=\"notes.bin\""))
        assertEquals("_.._etc_passwd", name("attachment;filename*=UTF-8''..%2F..%2Fetc%2Fpasswd"))
        assertEquals("5b0e.bin", name(null))
    }
}
