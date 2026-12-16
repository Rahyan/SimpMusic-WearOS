package com.maxrave.kotlinytmusicscraper

import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.PlaybackTimeouts
import com.maxrave.common.playbackHttpHeaders
import com.maxrave.kotlinytmusicscraper.utils.StandaloneWebPlayer
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response

/** Real integrated resolver, with only its native provider faulted inside the isolated test UID. */
class IntegratedGuestFallbackTest {
    @Test fun bluetoothRecoversFromANativeTimeoutAndThenARefusal(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("integratedGuestFallback") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(Build.MODEL == "SM-R890" && args.getString("expectedModel") == Build.MODEL)
        check(context.applicationContext is com.maxrave.common.EmbeddedPlaybackClient)
        val record = JSONObject().put("scope", "isolated UID, Bluetooth-bound integrated guest resolver; injected native faults, real standalone/media requests, no sound")
        val samples = JSONArray(); record.put("samples", samples)
        val calls = AtomicInteger()
        val nativeInterrupted = AtomicBoolean()
        val wake = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SimpMusic:isolatedIntegratedGuest")
        val activity = openPlaybackProbe()
        val youtube = YouTube(context).apply { setProxyFallbackEnabled(false) }
        val webDelegate = YouTube::class.java.getDeclaredField("standaloneWebPlayerDelegate")
            .apply { isAccessible = true }.get(youtube) as Lazy<*>
        val web = webDelegate.value as StandaloneWebPlayer
        val traceStarted = SystemClock.elapsedRealtime()
        val httpEvents = java.util.concurrent.ConcurrentLinkedQueue<JSONObject>()
        val http = StandaloneWebPlayer::class.java.getDeclaredField("http").apply { isAccessible = true }
        http.set(web, (http.get(web) as OkHttpClient).newBuilder().apply {
            if (args.getString("http1") == "true") protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        }.eventListenerFactory { call ->
            val kind = if (call.request().url.encodedPath.startsWith("/s/player/")) "public_player"
                else if (call.request().url.host == "www.youtube.com") "guest_page" else "api_or_interpreter"
            object : okhttp3.EventListener() {
                private val start = SystemClock.elapsedRealtime()
                private val row = JSONObject().put("kind", kind).put("startOffsetMs", start - traceStarted)
                private fun event(key: String) { synchronized(row) { row.put(key, SystemClock.elapsedRealtime() - start) } }
                override fun callStart(call: okhttp3.Call) { httpEvents.add(row) }
                override fun connectionAcquired(call: okhttp3.Call, connection: okhttp3.Connection) {
                    synchronized(row) { row.put("protocol", connection.protocol().toString()) }; event("connectedMs")
                }
                override fun responseHeadersEnd(call: okhttp3.Call, response: okhttp3.Response) {
                    synchronized(row) { row.put("httpCode", response.code) }; event("headersMs")
                }
                override fun responseBodyEnd(call: okhttp3.Call, byteCount: Long) {
                    synchronized(row) { row.put("bodyBytes", byteCount) }; event("bodyMs")
                }
                override fun callEnd(call: okhttp3.Call) {
                    if (kind == "public_player") synchronized(row) { row.put("phaseAtEnd", web.phase) }
                    event("doneMs")
                }
                override fun callFailed(call: okhttp3.Call, ioe: IOException) {
                    synchronized(row) { row.put("errorType", ioe.javaClass.simpleName) }; event("failedMs")
                }
            }
        }.build())
        record.put("http1Only", args.getString("http1") == "true")
        val guest = (YouTube::class.java.getDeclaredField("guestPlayer\$delegate")
            .apply { isAccessible = true }.get(youtube) as Lazy<*>).value!!
        // Do not modify the global NewPipe downloader: profile validation and all
        // standalone traffic remain real requests over the selected transport.
        guest.javaClass.getDeclaredField("downloader").apply { isAccessible = true }.set(guest, object : Downloader() {
            override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
                if (calls.incrementAndGet() == 1) {
                    try { Thread.sleep(25_000) }
                    catch (_: InterruptedException) { nativeInterrupted.set(true); Thread.currentThread().interrupt() }
                    throw IOException("Injected native timeout")
                }
                return Response(403, "Injected refusal", emptyMap(), "{}", request.url())
            }
        })
        val media = OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
        var transport: BoundProbeTransport? = null
        wake.acquire(8 * 60_000L)
        try {
            transport = BoundProbeTransport.bluetooth(context)
            record.put("boundTransport", "BLUETOOTH").put("wifiHeldForAdb", true)
            for ((index, id) in listOf("dX3k_QDnzHE", "dQw4w9WgXcQ", "kJQP7kiw5Fk").withIndex()) {
                if (index == 2) web.clear() // A discarded warm context must restore native-first order.
                transport.checkBound()
                val sample = JSONObject().put("videoId", id).put("nativeFault",
                    when (index) { 0 -> "timeout"; 1 -> "not_started_verified_warm_web"; else -> "403" })
                samples.put(sample)
                val start = SystemClock.elapsedRealtime()
                val response = youtube.player(id).getOrThrow().second
                val elapsed = SystemClock.elapsedRealtime() - start
                sample.put("resolveMs", elapsed)
                if (index == 1) assertEquals("A verified warm recovery must skip the failed native provider", 1, calls.get())
                assertTrue("The whole integrated lookup must remain bounded", elapsed < PlaybackTimeouts.EMBEDDED_LOOKUP_MS + 2_000)
                assertTrue(webDelegate.isInitialized())
                assertEquals(206, web.laterHttpCode)
                val format = checkNotNull(response.streamingData).adaptiveFormats.first { it.itag == if (index == 1) 251 else 140 }
                val url = checkNotNull(format.url)
                val client = android.net.Uri.parse(url).getQueryParameter("c")
                assertEquals("WEB_REMIX", client)
                val headers = playbackHttpHeaders(client)
                val expected = checkNotNull(format.contentLength)
                check(expected in 2_162_688..8_388_608)
                // A complete first file plus a late range from the following Opus track.
                val offset = if (index == 0) 0L else 2_097_152L
                val bytes = if (index == 0) expected else 65_536L
                media.newCall(Request.Builder().url(url).header("User-Agent", headers.userAgent)
                    .header("Origin", checkNotNull(headers.origin)).header("Referer", checkNotNull(headers.referer))
                    .header("Range", "bytes=$offset-${offset + bytes - 1}").build()).execute().use { reply ->
                    assertEquals(206, reply.code)
                    var read = 0L
                    checkNotNull(reply.body).byteStream().use { input ->
                        val buffer = ByteArray(8_192)
                        while (true) { val n = input.read(buffer); if (n < 0) break; read += n; check(read <= bytes) }
                    }
                    assertEquals(bytes, read)
                    sample.put("mediaHttpCode", reply.code).put("audioBytes", read).put("expectedBytes", bytes).put("offset", offset)
                }
                transport.checkBound()
            }
            assertTrue(nativeInterrupted.get())
            assertEquals(2, calls.get())
            record.put("nativeTimeoutInterrupted", true).put("warmRecoverySkippedNative", true)
                .put("outcome", "INTEGRATED_BLUETOOTH_NATIVE_TIMEOUT_AND_REFUSAL_RECOVERED")
        } catch (failure: Throwable) {
            record.put("errorType", failure.javaClass.simpleName)
            (failure as? com.maxrave.common.StreamResolutionException)?.let { record.put("failureReason", it.reason.name) }
            throw failure
        } finally {
            record.put("nativeRequests", calls.get()).put("nativeTimeoutInterrupted", nativeInterrupted.get())
            record.put("httpTimings", JSONArray(httpEvents.toList()))
            if (webDelegate.isInitialized()) {
                record.put("webPhase", web.phase).put("webFailureType", web.failureType)
                    .put("laterHttpCode", web.laterHttpCode).put("contextRefreshes", web.contextRefreshCount)
                    .put("browserErrorCodes", web.browserErrorCodes).put("cachedPublicDecoder", web.reusedPublicPlayer)
                web.close()
            }
            media.connectionPool.evictAll()
            transport?.let { record.put("transportRestored", it.close()) }
            if (wake.isHeld) wake.release()
            closePlaybackProbe(activity)
            if (!record.has("outcome")) record.put("outcome", "FAILED")
            InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                putString("standaloneWebProbeJson", record.toString())
            })
            android.util.Log.i("StandaloneWebProbe", record.toString())
        }
    }
}
