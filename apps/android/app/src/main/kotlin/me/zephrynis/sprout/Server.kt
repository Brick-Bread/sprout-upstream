package me.zephrynis.sprout

import android.content.Context
import android.net.Uri
import java.net.IDN

/** The Sprout server that the app shows. An address is an origin, such as `https://sprout.example.com:8444`. */
object Server {
    private const val ADDRESS = "address"

    private fun preferences(context: Context) = context.getSharedPreferences("server", Context.MODE_PRIVATE)

    /** Null until someone has set one up. */
    fun address(context: Context): String? = preferences(context).getString(ADDRESS, null)

    fun remember(context: Context, address: String) = preferences(context).edit().putString(ADDRESS, address).apply()

    fun forget(context: Context) = preferences(context).edit().clear().apply()

    /**
     * What someone may have meant by what they typed, likeliest first: `sprout.example.com` is tried with https before
     * http. Empty if it cannot be an address.
     */
    fun candidates(typed: String): List<String> {
        val text = typed.trim()
        val schemes = if (text.contains("://")) listOf("") else listOf("https://", "http://")
        return schemes.mapNotNull { originOf(Uri.parse(it + text)) }
    }

    /** Whether a page or file is the server's own, rather than somewhere it links to. */
    fun owns(address: String, url: Uri) = originOf(url) == address

    /** The scheme, host and port of an http(s) address, written the one way that they are compared in. */
    private fun originOf(url: Uri): String? {
        val scheme = url.scheme?.lowercase()
        // The web engine writes hosts such as bücher.example in ASCII, so they are here too.
        val host = try {
            url.host?.let(IDN::toASCII)?.lowercase()
        } catch (_: IllegalArgumentException) {
            null
        }
        if (scheme != "http" && scheme != "https" || host.isNullOrEmpty() || host.any { it.isWhitespace() }) return null
        val port = if (url.port == -1 || url.port == (if (scheme == "https") 443 else 80)) "" else ":${url.port}"
        return "$scheme://$host$port"
    }
}
