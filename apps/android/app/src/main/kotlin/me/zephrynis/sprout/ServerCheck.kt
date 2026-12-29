package me.zephrynis.sprout

import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException
import org.json.JSONException
import org.json.JSONObject

/** What was found at an address that someone typed. */
sealed interface Found {
    /** Sprout, at this origin. It may be another than the one typed, if that redirects. */
    data class Sprout(val address: String) : Found

    /** Something that is not Sprout. */
    data object Other : Found

    /** A server whose certificate Android does not trust. */
    data object Untrusted : Found

    data object Silence : Found
}

/** Looks for Sprout wherever [typed] may mean. Takes as long as the network does. */
fun findSprout(typed: String): Found {
    var best: Found = Found.Silence
    for (address in Server.candidates(typed)) {
        when (val found = askAt(address)) {
            is Found.Sprout -> return found
            // Going on to plain http would be a way around the certificate.
            Found.Untrusted -> return found
            Found.Other -> best = found
            Found.Silence -> {}
        }
    }
    return best
}

/** Asks whether Sprout is at an origin, or at the one that it redirects to. */
private fun askAt(address: String): Found {
    var origin = address
    // Of a redirect only the origin counts, which is then asked itself: the app opens all of its pages there.
    repeat(MOST_REDIRECTS + 1) {
        val connection = URL("$origin/api/health").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = PATIENCE_MS
            connection.readTimeout = PATIENCE_MS
            val status = connection.responseCode
            if (status == 200 && isHealth(connection)) return Found.Sprout(origin)
            if (status !in 300..399) return Found.Other
            val next = redirectOf(connection)
            if (next == null || next == origin) return Found.Other
            origin = next
        } catch (error: IOException) {
            return if (isDistrust(error)) Found.Untrusted else Found.Silence
        } finally {
            connection.disconnect()
        }
    }
    return Found.Other
}

/** The origin that an answer redirects to. Null if that is not a web address. */
private fun redirectOf(connection: HttpURLConnection): String? = try {
    connection.getHeaderField("Location")?.let { Server.candidates(URL(connection.url, it).toString()).singleOrNull() }
} catch (_: MalformedURLException) {
    null
}

/** The API answers with `{"ok":true}`. Reads no more than that takes, whatever is there instead. */
private fun isHealth(connection: HttpURLConnection): Boolean {
    val start = CharArray(200)
    val length = connection.inputStream.reader().use { it.read(start) }
    return try {
        length > 0 && JSONObject(String(start, 0, length)).optBoolean("ok")
    } catch (_: JSONException) {
        false
    }
}

/** Whether a connection failed because of the server's certificate. Other TLS errors mean that it speaks no https. */
internal fun isDistrust(error: IOException) = generateSequence<Throwable>(error) { it.cause }.any {
    it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException
}

private const val MOST_REDIRECTS = 5
private const val PATIENCE_MS = 10_000
