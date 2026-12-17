package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestAudioHandshake
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class GuestAudioHandshakeTest {
    private val worker = Executors.newSingleThreadExecutor()
    private val base = OkHttpClient()
    private val input = "https://a.googlevideo.com/videoplayback?before=1".toHttpUrl()
    private val resolved = input.newBuilder().query("after=2").build()
    private val ready = CountDownLatch(1)
    private val requests = AtomicInteger()
    private val sent = AtomicReference<Request>()

    @After fun stopWorker() {
        worker.shutdownNow()
    }

    // Exercise the actual interceptor with an in-memory terminal response. The
    // production network interceptor normally runs after connection setup.
    private fun start(reject: Boolean = false, full: Boolean = true) =
        requireNotNull(GuestAudioHandshake.start(worker, base, input) { client, address ->
            assertSame(base.connectionPool, client.connectionPool)
            assertNull(address.query)
            val test = OkHttpClient.Builder()
                .addInterceptor(client.networkInterceptors.single())
                .addInterceptor { chain ->
                    requests.incrementAndGet()
                    sent.set(chain.request())
                    if (reject) throw IOException("rejected")
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(206).message("OK").body("fixture".toResponseBody()).build()
                }.build()
            val request = Request.Builder().url(address).header("Range", "bytes=10-30").build()
            ready.countDown()
            test.newCall(request).execute().use { full }
        })

    @Test fun sendsOnlyFinalUrlAndKeepsRangeHeaders() {
        start().use {
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            assertEquals(0, requests.get())
            assertEquals(true, it.finish(resolved))
        }
        assertEquals(1, requests.get())
        assertEquals(resolved, sent.get().url)
        assertEquals("bytes=10-30", sent.get().header("Range"))
    }

    @Test fun changesToHostPortOrPathRequireOrdinaryRequest() {
        for (url in listOf(resolved.newBuilder().query(null).build(), resolved.newBuilder().host("b.googlevideo.com").build(),
            resolved.newBuilder().port(8443).build(), resolved.newBuilder().encodedPath("/different").build())) {
            start().use { assertNull(it.finish(url)) }
        }
        assertEquals(0, requests.get())
    }

    @Test fun aRejectionOrShortReadNeverTurnsIntoAnotherNetworkAttempt() {
        start(reject = true).use { pending ->
            val error = assertThrows(IOException::class.java) { pending.finish(resolved) }
            assertEquals("rejected", error.message)
        }
        start(full = false).use { assertEquals(false, it.finish(resolved)) }
        assertEquals(2, requests.get())
    }

    @Test fun earlyConnectionErrorCanUseTheNormalRangeCheck() {
        GuestAudioHandshake.start(worker, base, input) { _, _ -> throw IOException("no connection") }!!
            .use { assertNull(it.finish(resolved)) }
    }

    @Test fun closingUnresolvedCheckReleasesWorkerWithoutSendingAnything() {
        start().use { assertTrue(ready.await(3, TimeUnit.SECONDS)) }
        worker.submit {}.get(2, TimeUnit.SECONDS)
        assertEquals(0, requests.get())
    }

    @Test fun onlyDirectHttpsMediaOriginsCanStartAheadOfTime() {
        fun skipped(url: HttpUrl, client: OkHttpClient = base) {
            assertNull(GuestAudioHandshake.start(worker, client, url) { _, _ -> error("unexpected lookup") })
        }
        for (url in listOf(
            "http://a.googlevideo.com/video", "https://a.googlevideo.com.example.org/video",
            "https://a.googlevideo.com:8443/video", "https://name@a.googlevideo.com/video",
            "https://a.googlevideo.com/video#fragment",
        )) skipped(url.toHttpUrl())
        skipped(input, base.newBuilder().proxy(Proxy.NO_PROXY).build())
        worker.shutdownNow()
        skipped(input)
    }
}
