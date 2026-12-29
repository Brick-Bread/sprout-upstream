package me.zephrynis.sprout

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * What a job in the background fetches. It follows no redirects, because a session or an update is only for the
 * address it was meant for, and it neither waits nor reads forever.
 */
class Fetcher {
    @Volatile
    private var connection: HttpURLConnection? = null

    @Volatile
    var isStopped = false
        private set

    /** For good, and from any thread. Whoever waits for an answer gets an [IOException]. */
    fun stop() {
        isStopped = true
        connection?.disconnect()
    }

    /** Writes the answer to [output] if its status is 200, and returns the status. */
    @Throws(IOException::class)
    fun fetch(address: String, limit: Long, output: OutputStream, cookies: String? = null): Int {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = PATIENCE_MS
        connection.readTimeout = PATIENCE_MS
        if (cookies != null) connection.setRequestProperty("Cookie", cookies)
        this.connection = connection
        try {
            stopIf(isStopped)
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_OK) {
                val end = System.nanoTime() + LONGEST_NS
                val buffer = ByteArray(16 * 1024)
                var size = 0L
                while (true) {
                    val count = connection.inputStream.read(buffer)
                    stopIf(isStopped || System.nanoTime() > end)
                    if (count < 0) break
                    size += count
                    stopIf(size > limit)
                    output.write(buffer, 0, count)
                }
            }
            stopIf(isStopped)
            return status
        } finally {
            connection.disconnect()
        }
    }

    private fun stopIf(isOver: Boolean) {
        if (isOver) throw IOException("Stopped, or too much or too slow an answer")
    }

    private companion object {
        const val PATIENCE_MS = 15_000

        /** Android ends a job after ten minutes at the latest. */
        const val LONGEST_NS = 9 * 60 * 1_000_000_000L
    }
}
