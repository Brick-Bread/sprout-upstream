package me.zephrynis.sprout

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A small web server on this machine. It answers with 404 where it has no page. */
class TestServer : Closeable {
    class Page(val body: ByteArray = ByteArray(0), val status: Int = 200, val headers: String = "") {
        constructor(body: String) : this(body.toByteArray())
    }

    val pages = ConcurrentHashMap<String, Page>()

    /** The first lines of every request, up to the empty one. */
    val requests = CopyOnWriteArrayList<List<String>>()

    /** Takes requests, but never answers them. */
    @Volatile
    var isStuck = false

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val address = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            try {
                while (true) socket.accept().let { thread(isDaemon = true) { answer(it) } }
            } catch (_: SocketException) {
                // Closed.
            }
        }
    }

    private fun answer(client: Socket) = client.use {
        val request = client.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
        requests += request
        if (isStuck) {
            client.getInputStream().read()
            return@use
        }
        val page = pages[request.first().split(' ')[1]] ?: Page(status = 404)
        client.getOutputStream().apply {
            write("HTTP/1.1 ${page.status} Test\r\nContent-Length: ${page.body.size}\r\nConnection: close\r\n${page.headers}\r\n".toByteArray())
            write(page.body)
            flush()
        }
    }

    override fun close() = socket.close()
}
