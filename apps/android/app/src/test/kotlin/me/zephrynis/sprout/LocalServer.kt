package me.zephrynis.sprout

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** A web server on this computer that answers every request for a path as [answer] says: with a status, headers and a body. */
class LocalServer(private val answer: (path: String) -> String) : Closeable {
    private val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val host = "127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                runCatching {
                    socket.accept().use { client ->
                        client.soTimeout = 2000
                        val request = client.getInputStream().bufferedReader()
                        val path = request.readLine().split(' ')[1]
                        while (request.readLine().isNotEmpty()) Unit
                        client.getOutputStream().write(answer(path).toByteArray())
                    }
                }
            }
        }
    }

    override fun close() = socket.close()

    companion object {
        fun ok(body: String) = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
        fun redirect(to: String) = "HTTP/1.1 302 Found\r\nLocation: $to\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"

        /** Answers like Sprout, whose web app is there for every path that is not the API's. */
        fun sprout() = LocalServer { path -> if (path == "/api/health") ok("""{"ok":true}""") else ok("<!doctype html>") }
    }
}
