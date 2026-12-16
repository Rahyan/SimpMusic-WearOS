package com.maxrave.kotlinytmusicscraper

import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction
import com.maxrave.kotlinytmusicscraper.utils.NewPipeDownloaderImpl
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Slow/stalled phone-proxy equivalents over real loopback sockets, never physical radio changes. */
class ProxyFaultRecoveryTest {
    @Test fun cancellingAStalledPreflightClosesItsSocketWithoutChangingHealth(): Unit = runBlocking {
        val youtube = YouTube(allowed())
        val id = UUID.randomUUID().toString()
        val arrived = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = Thread {
                try { server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { }
                    arrived.countDown()
                    try { if (input.read() == -1) disconnected.countDown() }
                    catch (_: java.net.SocketException) { disconnected.countDown() }
                } } catch (_: java.io.IOException) { }
            }.apply { isDaemon = true; start() }
            val url = "http://127.0.0.1:${server.localPort}/googlevideo.com/videoplayback?c=VISIONOS&id=$id"
            val task = launch(Dispatchers.IO) { BlockingExtraction.run { youtube.preflightGoogleVideoOrTrue(url, id) } }
            try {
                assertTrue(arrived.await(3, TimeUnit.SECONDS))
                task.cancelAndJoin()
                assertTrue(disconnected.await(2, TimeUnit.SECONDS))
                assertFalse(StreamHealthRegistry.isUrlBlocked(url))
                assertFalse(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
            } finally { task.cancelAndJoin(); server.close(); worker.join(3_000) }
        }
    }
    @Test fun changingThePlaybackRouteCannotReuseAnIdleSocketFromTheOldRoute() {
        allowed()
        val downloader = NewPipeDownloaderImpl(null)
        downloader.setPlaybackRoute("fixture-wifi")
        val failure = AtomicReference<Throwable?>()
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val worker = Thread {
                try {
                    server.accept().use { old ->
                        old.soTimeout = 5_000
                        val input = old.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) { }
                        old.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: keep-alive\r\n\r\nold".toByteArray()); flush()
                        }
                        check(input.read() == -1) { "The old idle connection was reused after the route changed" }
                    }
                    server.accept().use { fresh ->
                        fresh.soTimeout = 5_000
                        val input = fresh.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) { }
                        fresh.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nnew".toByteArray()); flush()
                        }
                    }
                } catch (error: Throwable) { if (!server.isClosed) failure.set(error) }
            }.apply { isDaemon = true; start() }
            val url = "http://127.0.0.1:${server.localPort}/route"
            try {
                assertEquals("old", downloader.get(url).responseBody())
                downloader.setPlaybackRoute("fixture-phone-proxy")
                assertEquals("new", downloader.get(url).responseBody())
            } finally { server.close(); worker.join(3_000) }
            failure.get()?.let { throw AssertionError("Route fixture failed", it) }
        }
    }
    private fun allowed(): android.content.Context {
        assumeTrue(InstrumentationRegistry.getArguments().getString("candidateHttpRecovery") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(android.os.Build.MODEL.startsWith("sdk_"))
        return context
    }

    @Test fun aLateProbeCannotUndoANewerRuntimeRejection(): Unit = runBlocking {
        val youtube = YouTube(allowed())
        for (status in listOf(206, 503)) {
            val id = UUID.randomUUID().toString()
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val arrived = CountDownLatch(1)
                val reply = CountDownLatch(1)
                val worker = Thread {
                    server.accept().use { socket ->
                        socket.soTimeout = 8_000
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) { }
                        arrived.countDown()
                        check(reply.await(5, TimeUnit.SECONDS))
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status Fixture\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
                val url = "http://127.0.0.1:${server.localPort}/googlevideo.com/videoplayback?c=VISIONOS&id=$id"
                StreamHealthRegistry.rememberCandidate(id, 140, url)
                val probe = async(Dispatchers.IO) { youtube.preflightGoogleVideoOrTrue(url, id) }
                try {
                    assertTrue(arrived.await(5, TimeUnit.SECONDS))
                    // Playback rejects this URL while an earlier probe is still in flight.
                    StreamHealthRegistry.markPlaybackRejection(url, id, 140)
                    reply.countDown()
                    assertFalse("An older HTTP $status probe must not resurrect a newly rejected URL", probe.await())
                    assertTrue(StreamHealthRegistry.isUrlBlocked(url))
                    assertTrue(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
                } finally { reply.countDown(); server.close(); probe.cancelAndJoin(); worker.join(3_000) }
            }
        }
    }

    @Test fun aStalledProbeDoesNotBanTheClientOrPretendItWasValidated() {
        val youtube = YouTube(allowed())
        val id = UUID.randomUUID().toString()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val failure = AtomicReference<Throwable?>()
            val entered = CountDownLatch(1)
            val worker = Thread {
                try { server.accept().use { socket ->
                    socket.soTimeout = 8_000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    entered.countDown()
                    // No headers/body. OkHttp must end the request at its real preflight deadline.
                    check(socket.getInputStream().read() == -1)
                } } catch (error: Throwable) { if (!server.isClosed) failure.set(error) }
            }.apply { isDaemon = true; start() }
            try {
                val url = "http://127.0.0.1:${server.localPort}/googlevideo.com/videoplayback?c=VISIONOS&id=$id"
                StreamHealthRegistry.rememberCandidate(id, 140, url)
                StreamHealthRegistry.markClientFailure(id, "VISIONOS")
                assertTrue(youtube.preflightGoogleVideoOrTrue(url, id))
                assertTrue(entered.await(1, TimeUnit.SECONDS))
                assertTrue(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
                assertFalse(StreamHealthRegistry.isUrlBlocked(url))
                worker.join(3_000)
                assertFalse("The timed-out probe must release its socket", worker.isAlive)
                failure.get()?.let { throw AssertionError(it) }
            } finally { server.close(); worker.join(3_000) }
        }
    }

    @Test fun cancellingExtractionClosesItsActiveHttpSocketAndLeavesWorkersUsable(): Unit = runBlocking {
        allowed()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 8_000
            val received = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            val worker = Thread {
                try { server.accept().use { socket ->
                    socket.soTimeout = 8_000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    received.countDown()
                    try { check(socket.getInputStream().read() == -1) }
                    catch (_: SocketException) { /* A reset also proves cancellation closed the connection. */ }
                    closed.countDown()
                } } catch (error: Throwable) { if (!server.isClosed) failure.set(error) }
            }.apply { isDaemon = true; start() }
            val task = launch(Dispatchers.Default) {
                BlockingExtraction.run { NewPipeDownloaderImpl(null).get("http://127.0.0.1:${server.localPort}/stalled").responseBody() }
            }
            try {
                assertTrue(received.await(5, TimeUnit.SECONDS))
                task.cancelAndJoin()
                assertTrue("Cancelling must close the HTTP call, not just abandon its worker", closed.await(3, TimeUnit.SECONDS))
                assertEquals("next", BlockingExtraction.run { "next" })
                failure.get()?.let { throw AssertionError(it) }
            } finally { task.cancelAndJoin(); server.close(); worker.join(3_000) }
        }
    }
}
