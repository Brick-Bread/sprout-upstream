package me.zephrynis.sprout

import android.net.Uri
import android.webkit.URLUtil

/** Where an address that a page leads to is opened. */
enum class Place {
    /** In the app. */
    HERE,

    /** In the browser, or the app that is there for it. */
    ELSEWHERE,

    /** Not at all. */
    NOWHERE,
}

/** What the app makes of the addresses that it comes across. */
object Links {
    /**
     * Where a page at [from] may lead. The session is kept in here, so this shows the server's own pages and nothing
     * else, with one exception: people sign in, and connect a code host, on pages of others that send them back.
     *
     * [from] is null for a new window. The first address in one never passes for such a sign-in: the web app starts
     * those in its own window, while everything that people write links to opens in new ones.
     */
    fun placeOf(server: String, from: Uri?, to: Uri, isRedirect: Boolean): Place = when (to.scheme) {
        "http", "https" -> when {
            Server.owns(server, to) -> Place.HERE
            from == null -> Place.ELSEWHERE
            // Signing in can lead over several hosts, until one of them sends people back.
            !Server.owns(server, from) -> Place.HERE
            isRedirect && from.path.orEmpty().startsWith(SIGN_IN) -> Place.HERE
            returns(server, to) -> Place.HERE
            else -> Place.ELSEWHERE
        }
        "mailto" -> Place.ELSEWHERE
        else -> Place.NOWHERE
    }

    /** Whether this address is asked to send people back to where the server finishes a sign-in, as OAuth has it. */
    private fun returns(server: String, to: Uri): Boolean {
        val back = Uri.parse(to.getQueryParameter("redirect_uri") ?: return false)
        val path = back.path.orEmpty()
        return Server.owns(server, back) && (path.startsWith(SIGN_IN) || path.startsWith(CONNECT))
    }

    /** The address of a page such as `/issues/ENG-1`. Null if the path is not one, or could lead off the server. */
    fun pageAt(server: String, path: String): Uri? {
        if (!path.startsWith("/") || path.startsWith("//") || path.any { it == '\\' || it.isISOControl() }) return null
        return Uri.parse(server + path).takeIf { Server.owns(server, it) }
    }

    /** How people are told where they are: the host, and whether others can read along. What matters most is last. */
    fun nameOf(address: Uri): String {
        val port = if (address.port == -1) "" else ":${address.port}"
        return address.host + port + if (address.scheme == "http") " (http)" else ""
    }

    /** What to save a download as. Android itself only understands names like the server's from version 15 on. */
    fun fileName(address: String, disposition: String?, type: String?): String {
        val sent = Regex("""filename\*=UTF-8''([^;\s]+)""", RegexOption.IGNORE_CASE).find(disposition.orEmpty())
        val name = sent?.let { Uri.decode(it.groupValues[1]) } ?: URLUtil.guessFileName(address, disposition, type)
        // Only a name: it must not choose the folder, nor use what file systems refuse.
        return name.replace(Regex("""[\p{Cntrl}/\\:*?"<>|]"""), "_").trimStart('.').ifBlank { "download" }
    }

    private const val SIGN_IN = "/api/auth/oidc/"
    private const val CONNECT = "/api/connect/"
}
