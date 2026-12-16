package com.maxrave.kotlinytmusicscraper

import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.kotlinytmusicscraper.utils.PlayerCandidate
import com.maxrave.kotlinytmusicscraper.utils.PlayerCandidateRecovery
import com.maxrave.kotlinytmusicscraper.utils.pickPlayerCandidate
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real OkHttp/preflight requests against an original loopback fixture, never YouTube or hardware. */
class CandidateHttpRecoveryTest {
    private fun allowed(): android.content.Context {
        assumeTrue(InstrumentationRegistry.getArguments().getString("candidateHttpRecovery") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(android.os.Build.MODEL.startsWith("sdk_"))
        return context
    }

    private fun server(statuses: List<Int>, requestCheck: (String) -> Unit = {}, test: (String, AtomicInteger) -> Unit) {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val requests = AtomicInteger()
            val failure = AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    for (status in statuses) server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream().bufferedReader()
                        val first = input.readLine(); check(first.startsWith("GET "))
                        requestCheck(first)
                        val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                        check(headers.any { it.equals("Range: bytes=0-0", true) })
                        requests.incrementAndGet()
                        val response = if (status == 206) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-0/16\r\nContent-Length: 1\r\nConnection: close\r\n\r\nx"
                            else "HTTP/1.1 $status Fixture\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().apply { write(response.toByteArray()); flush() }
                    }
                } catch (error: Throwable) { if (!server.isClosed) failure.set(error) }
            }.apply { isDaemon = true; start() }
            try { test("http://127.0.0.1:${server.localPort}/googlevideo.com/videoplayback", requests) }
            finally { server.close(); worker.join(3000) }
            failure.get()?.let { throw AssertionError("Loopback HTTP fixture failed", it) }
        }
    }

    @Test fun aRejectedFormatCannotHideAWorkingHttpReplacement() {
        val youtube = YouTube(allowed())
        val id = UUID.randomUUID().toString()
        server(listOf(403, 206)) { base, requests ->
            val rejected = PlayerCandidate(251, "$base?c=VISIONOS&id=$id&format=bad")
            val replacement = PlayerCandidate(140, "$base?c=VISIONOS&id=$id&format=good")
            val actual = pickPlayerCandidate(id, listOf(rejected, replacement), 2) { youtube.preflightGoogleVideoOrTrue(it.url, id) }
            assertEquals(replacement, actual)
            assertEquals(2, requests.get())
            assertTrue(StreamHealthRegistry.isUrlBlocked(rejected.url))
            assertFalse(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
        }
    }

    @Test fun anInconclusiveHttpReplyCannotClearTheClientPenalty() {
        val youtube = YouTube(allowed())
        val id = UUID.randomUUID().toString()
        server(listOf(503)) { base, requests ->
            val url = "$base?c=VISIONOS&id=$id"
            StreamHealthRegistry.rememberCandidate(id, 251, url)
            StreamHealthRegistry.markClientFailure(id, "VISIONOS")
            assertTrue(youtube.preflightGoogleVideoOrTrue(url, id))
            assertEquals(1, requests.get())
            assertTrue(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
        }
    }

    @Test fun resolvedSignaturesAreProbedUnchangedWithoutStartingAnotherExtractor() {
        val youtube = YouTube(allowed())
        val delegate = YouTube::class.java.getDeclaredField("mAppService\$delegate").apply { isAccessible = true }.get(youtube) as Lazy<*>
        assertFalse(delegate.isInitialized())
        val query = "c=VISIONOS&n=already%2Bdecoded%3D&sig=original%2Fsignature"
        server(listOf(206), requestCheck = { line ->
            assertEquals("GET /googlevideo.com/videoplayback?$query HTTP/1.1", line)
        }) { base, requests ->
            assertTrue(youtube.preflightGoogleVideoOrTrue("$base?$query"))
            assertEquals(1, requests.get())
        }
        assertFalse(delegate.isInitialized())
    }

    @Test fun aRecentRuntimeRejectionDoesNotPreemptAHealthyLaterStage() {
        val youtube = YouTube(allowed())
        val id = UUID.randomUUID().toString()
        server(listOf(206), requestCheck = { line -> assertTrue(line.contains("c=ANDROID")) }) { base, requests ->
            val failed = PlayerCandidate(251, "$base?c=VISIONOS&id=$id&old=1")
            StreamHealthRegistry.markPlaybackRejection(failed.url, id, failed.itag)
            val recovery = PlayerCandidateRecovery<String>()
            fun accept(name: String, candidate: PlayerCandidate) = recovery.accept(name, listOf(candidate),
                { StreamHealthRegistry.shouldTryClientLater(id, it.url) }) { candidates ->
                pickPlayerCandidate(id, candidates, 2) { youtube.preflightGoogleVideoOrTrue(it.url, id) } != null
            }
            assertFalse(accept("newpipe", PlayerCandidate(251, "$base?c=VISIONOS&id=$id&fresh=1")))
            assertTrue(accept("direct", PlayerCandidate(140, "$base?c=ANDROID&id=$id")))
            assertEquals(1, requests.get())
            assertTrue(StreamHealthRegistry.isUrlBlocked(failed.url))
        }
    }
}
