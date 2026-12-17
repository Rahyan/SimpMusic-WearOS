package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.kotlinytmusicscraper.utils.NewPipeDownloaderImpl
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class PlaybackProxyTest {
    @Test fun socketsAreSharedOnlyWithinTheActiveRouteAndProxy() {
        val downloader = NewPipeDownloaderImpl(null)
        assertNull(downloader.playbackPool("wifi", null))
        downloader.setPlaybackRoute("wifi")
        val direct = requireNotNull(downloader.playbackPool("wifi", null))
        downloader.setPlaybackRoute("wifi")
        assertSame(direct, downloader.playbackPool("wifi", null))
        assertNull(downloader.playbackPool("bt", null))
        downloader.setPlaybackRoute("bt")
        val bluetooth = requireNotNull(downloader.playbackPool("bt", null))
        assertNotSame(direct, bluetooth)
        assertNull(downloader.playbackPool("wifi", null))
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 8080))
        assertNull(downloader.playbackPool("bt", proxy))
        downloader.setProxy(proxy)
        assertNull(downloader.playbackPool("bt", null))
        assertNull(downloader.playbackPool("bt", proxy))
        downloader.setPlaybackRoute("bt-proxy")
        assertNotSame(bluetooth, requireNotNull(downloader.playbackPool("bt-proxy", proxy)))
    }

    @Test fun changingTheConfiguredProxyMovesSubsequentExtractorRequests() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { first ->
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { second ->
                fun proxy(server: ServerSocket) = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", server.localPort))
                fun server(socket: ServerSocket, reply: String): Thread {
                    socket.soTimeout = 3_000
                    return Thread {
                        socket.accept().use { connection ->
                            val reader = connection.getInputStream().bufferedReader()
                            assertEquals("GET http://upstream.invalid/probe HTTP/1.1", reader.readLine())
                            while (!reader.readLine().isNullOrEmpty()) { }
                            connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 1\r\nConnection: close\r\n\r\n$reply".toByteArray())
                        }
                    }.apply { isDaemon = true; start() }
                }
                val one = server(first, "A"); val two = server(second, "B")
                val downloader = NewPipeDownloaderImpl(proxy(first))
                assertEquals("A", downloader.get("http://upstream.invalid/probe").responseBody())
                downloader.setProxy(proxy(second))
                assertEquals("B", downloader.get("http://upstream.invalid/probe").responseBody())
                one.join(2_000); two.join(2_000)
                assertFalse(one.isAlive || two.isAlive)
            }
        }
    }

    @Test fun offlinePolicyBlocksTheExtractorBeforeOpeningASocket() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 250
            val previous = WatchOfflinePolicy.enabled
            try {
                WatchOfflinePolicy.enabled = true
                try { NewPipeDownloaderImpl(null).get("http://127.0.0.1:${server.localPort}/probe"); fail("Expected offline guard") }
                catch (_: java.io.IOException) { }
                try { server.accept().close(); fail("No network request should be made") }
                catch (_: SocketTimeoutException) { }
            } finally { WatchOfflinePolicy.enabled = previous }
        }
    }
}
