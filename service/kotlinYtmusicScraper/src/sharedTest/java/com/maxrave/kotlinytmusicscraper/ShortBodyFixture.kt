package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.NewPipeDownloaderImpl
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Close a loopback HTTP connection mid-body and let the real downloader classify it. */
internal fun readTruncatedReply(code: Int): Nothing {
    val host = "127.0.0.1"
    ServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
        server.soTimeout = 5_000
        val producer = FutureTask {
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                while (!input.readLine().isNullOrEmpty()) Unit
                val reply = "HTTP/1.1 $code Test\r\nConnection: close\r\nContent-Length: 100\r\n\r\ncut"
                socket.getOutputStream().write(reply.toByteArray(Charsets.US_ASCII))
            }
        }
        thread(isDaemon = true, name = "short-body-fixture") { producer.run() }
        try {
            val port = server.localPort
            NewPipeDownloaderImpl(Proxy.NO_PROXY).get("http://$host:$port/visitor_id")
            error("Truncated HTTP body was accepted")
        } finally {
            producer.get(6, TimeUnit.SECONDS)
        }
    }
}
