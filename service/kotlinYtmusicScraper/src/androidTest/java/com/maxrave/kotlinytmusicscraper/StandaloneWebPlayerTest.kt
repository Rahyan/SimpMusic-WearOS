package com.maxrave.kotlinytmusicscraper

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.playbackHttpHeaders
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.utils.StandaloneWebPlayer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test

/** Tests the shipping provider directly, independent of whether the primary native client works. */
class StandaloneWebPlayerTest {
    @Test fun coldAndWarmGuestFallbacksDeliverCompleteAudioWithoutWebView(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("standaloneWebProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        val arguments = InstrumentationRegistry.getArguments()
        val physicalWatch = arguments.getString("physicalWatchProbe") == "true" &&
            arguments.getString("expectedModel") == Build.MODEL && Build.MODEL == "SM-R890"
        check(Build.MODEL.startsWith("sdk_") || physicalWatch) {
            "Use an owned emulator or explicitly opt in the owned SM-R890 watch"
        }
        val route = if (physicalWatch) "owned-watch" else "owned-emulator"
        check(context.applicationContext is com.maxrave.common.EmbeddedPlaybackClient)
        com.maxrave.kotlinytmusicscraper.utils.NewPipeUtils(com.maxrave.kotlinytmusicscraper.utils.NewPipeDownloaderImpl(null))
        val record = JSONObject().put("model", Build.MODEL).put("scope", "shipping standalone guest provider; no WebView, account, companion or sound")
        val samples = JSONArray(); record.put("samples", samples)
        val engine = StandaloneWebPlayer(context)
        val traceStarted = SystemClock.elapsedRealtime()
        val traceUptime = SystemClock.uptimeMillis()
        val httpEvents = java.util.concurrent.ConcurrentLinkedQueue<JSONObject>()
        if (arguments.getString("httpTimings") == "true") {
            val field = StandaloneWebPlayer::class.java.getDeclaredField("http").apply { isAccessible = true }
            val traced = (field.get(engine) as OkHttpClient).newBuilder().eventListenerFactory { call ->
                val kind = when (call.request().url.host) {
                    "www.youtube.com" -> if (call.request().url.encodedPath.startsWith("/s/player/")) "public_player" else "guest_page"
                    "music.youtube.com" -> "music_player"
                    "jnn-pa.googleapis.com" -> "integrity"
                    else -> "media_or_interpreter"
                }
                object : okhttp3.EventListener() {
                    private val begin = SystemClock.elapsedRealtime()
                    // Align transfers with the phase trace, including concurrent cold setup.
                    private val row = JSONObject().put("kind", kind).put("startOffsetMs", begin - traceStarted)
                    private fun event(name: String) { synchronized(row) { row.put(name, SystemClock.elapsedRealtime() - begin) } }
                    override fun callStart(call: okhttp3.Call) { if (httpEvents.size < 40) httpEvents.add(row) }
                    override fun dnsStart(call: okhttp3.Call, domainName: String) { event("dnsStartMs") }
                    override fun dnsEnd(call: okhttp3.Call, domainName: String, inetAddressList: List<java.net.InetAddress>) { event("dnsEndMs") }
                    override fun secureConnectStart(call: okhttp3.Call) { event("tlsStartMs") }
                    override fun secureConnectEnd(call: okhttp3.Call, handshake: okhttp3.Handshake?) { event("tlsEndMs") }
                    override fun responseHeadersStart(call: okhttp3.Call) { event("headersMs") }
                    override fun callEnd(call: okhttp3.Call) { event("doneMs") }
                    override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) { event("failedMs") }
                }
            }.build()
            field.set(engine, traced)
        }
        val locale = YouTubeLocale(gl = "US", hl = "en")
        assertEquals(60_000L, engine.timeoutMs(locale, route))
        val activity = openPlaybackProbe()
        val wakeLock = context.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SimpMusic:isolatedGuestProbe")
        wakeLock.acquire(15 * 60_000L)
        val phaseChanges = java.util.concurrent.ConcurrentLinkedQueue<JSONObject>()
        val tracing = java.util.concurrent.atomic.AtomicBoolean(true)
        val tracer = Thread({
            var previous = ""
            while (tracing.get()) {
                val next = engine.phase
                if (next != previous) {
                    phaseChanges.add(JSONObject().put("phase", next).put("elapsedMs", SystemClock.elapsedRealtime() - traceStarted)
                        .put("uptimeMs", SystemClock.uptimeMillis() - traceUptime))
                    previous = next
                }
                Thread.sleep(50)
            }
        }, "standalone-phase-probe").apply { start() }
        var firstUrl: String? = null
        if (InstrumentationRegistry.getArguments().getString("cookies") == "none") {
            val field = StandaloneWebPlayer::class.java.getDeclaredField("http").apply { isAccessible = true }
            field.set(engine, (field.get(engine) as OkHttpClient).newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).build())
            record.put("anonymousCookiePolicy", "none")
        }
        val client = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
        var transport: BoundProbeTransport? = null
        try {
            if (arguments.getString("transport") == "bt") {
                check(physicalWatch)
                transport = BoundProbeTransport.bluetooth(context)
                record.put("boundTransport", "BLUETOOTH").put("wifiHeldForAdb", true)
            }
            for ((index, id) in listOf("dX3k_QDnzHE", "dQw4w9WgXcQ", "kJQP7kiw5Fk").withIndex()) {
                transport?.checkBound()
                val started = SystemClock.elapsedRealtime()
                val sample = JSONObject().put("videoId", id).put("pssBeforeKb", android.os.Debug.getPss()); samples.put(sample)
                val response = engine.player(id, "fallbackFixture1", YouTubeLocale(gl = "US", hl = "en"), route)
                assertEquals(20_000L, engine.timeoutMs(locale, route))
                assertEquals(60_000L, engine.timeoutMs(locale, "other-route"))
                sample.put("resolveMs", SystemClock.elapsedRealtime() - started).put("pssAfterKb", android.os.Debug.getPss())
                sample.put("contextRefreshes", engine.contextRefreshCount)
                sample.put("publicDecoderCacheHit", engine.reusedPublicPlayer)
                val formats = checkNotNull(response.streamingData).adaptiveFormats
                val format = formats.first { it.itag == if (index == 1) 251 else 140 }
                val url = checkNotNull(format.url)
                if (index == 0) firstUrl = url
                val headers = playbackHttpHeaders(android.net.Uri.parse(url).getQueryParameter("c"))
                val expected = checkNotNull(format.contentLength)
                check(expected in 1..8_388_608)
                client.newCall(Request.Builder().url(url).header("User-Agent", headers.userAgent)
                    .header("Origin", checkNotNull(headers.origin)).header("Referer", checkNotNull(headers.referer))
                    .header("Range", "bytes=0-${expected - 1}").build()).execute().use {
                    sample.put("mediaHttpCode", it.code).put("itag", format.itag)
                    assertEquals(206, it.code)
                    var count = 0L
                    checkNotNull(it.body).byteStream().use { input ->
                        val buffer = ByteArray(8_192)
                        while (true) { val n = input.read(buffer); if (n < 0) break; count += n; check(count <= expected) }
                    }
                    sample.put("audioBytes", count).put("expectedBytes", expected)
                    assertEquals(expected, count)
                }
                transport?.checkBound()
            }
            val holdSeconds = InstrumentationRegistry.getArguments().getString("holdSeconds")?.toLong() ?: 0
            require(holdSeconds in 0..90)
            if (holdSeconds > 0) {
                val until = SystemClock.elapsedRealtime() + holdSeconds * 1_000
                while (SystemClock.elapsedRealtime() < until) Thread.sleep(minOf(1_000, until - SystemClock.elapsedRealtime()).coerceAtLeast(1))
                record.put("delayedReadAfterSeconds", holdSeconds)
                client.newCall(Request.Builder().url(checkNotNull(firstUrl))
                    .header("User-Agent", com.maxrave.common.PlaybackUserAgents.WEB)
                    .header("Origin", "https://music.youtube.com").header("Referer", "https://music.youtube.com/")
                    .header("Range", "bytes=2097152-2162687").build()).execute().use {
                    record.put("delayedMediaHttpCode", it.code)
                    assertEquals(206, it.code)
                    val bytes = checkNotNull(it.body).bytes().size
                    record.put("delayedMediaBytes", bytes)
                    assertEquals(65_536, bytes)
                }
            }
            engine.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            val field = StandaloneWebPlayer::class.java.getDeclaredField("session").apply { isAccessible = true }
            val until = SystemClock.elapsedRealtime() + 5_000
            while (field.get(engine) != null && SystemClock.elapsedRealtime() < until) Thread.sleep(10)
            assertNull("Memory pressure must release the guest VM", field.get(engine))
            assertEquals(60_000L, engine.timeoutMs(locale, route))
            record.put("releasedOnMemoryPressure", true)
            val restarted = SystemClock.elapsedRealtime()
            val again = engine.player("dX3k_QDnzHE", "fallbackFixture2", YouTubeLocale(gl = "US", hl = "en"), "new-$route-route")
            assertEquals("dX3k_QDnzHE", again.videoDetails?.videoId)
            record.put("recreatedAfterTrimMs", SystemClock.elapsedRealtime() - restarted)
                .put("recreationContextRefreshes", engine.contextRefreshCount)
                .put("pssAfterRecreationKb", android.os.Debug.getPss())
                .put("reusedPublicDecoderAfterTrim", engine.reusedPublicPlayer)
            assertTrue("Memory cleanup must retain only the verified public decoder cache", engine.reusedPublicPlayer)
            val activeState = checkNotNull(field.get(engine))
            val timestamp = activeState.javaClass.getDeclaredField("timestamp").apply { isAccessible = true }.getInt(activeState)
            val publicUrl = "https://www.youtube.com${checkNotNull(engine.publicPlayerPath)}"
            val runtime = listOf("solver-polyfill.js", "solver-lib.js", "solver-host.js", "solver-core.js").joinToString("\u0000") { name ->
                context.assets.open("standalone-player/$name").bufferedReader().use { it.readText() }
            }
            val cache = com.maxrave.kotlinytmusicscraper.utils.PublicPlayerCache(java.io.File(context.cacheDir, "guest-public-player"),
                com.maxrave.kotlinytmusicscraper.utils.PublicPlayerCache.digest(runtime.toByteArray()))
            assertNotNull(cache.get(publicUrl))
            engine.close()
            val closedUntil = SystemClock.elapsedRealtime() + 5_000
            while (field.get(engine) != null && SystemClock.elapsedRealtime() < closedUntil) Thread.sleep(10)
            assertNull(field.get(engine))
            cache.put(publicUrl, timestamp, "throw new Error('invalid cached decoder fixture');")
            val invalid = StandaloneWebPlayer(context)
            try {
                assertTrue(runCatching { invalid.player("dX3k_QDnzHE", "fallbackFixture3", YouTubeLocale(gl = "US", hl = "en"), route) }.isFailure)
                assertNull("A bad cached decoder must not keep breaking future contexts", cache.get(publicUrl))
                record.put("invalidCachedDecoderEvicted", true)
            } finally { invalid.close() }
            record.put("outcome", "THREE_COMPLETE_FALLBACK_FILES_AND_TRIM_PASSED")
        } catch (failure: Throwable) {
            record.put("errorType", failure.javaClass.simpleName)
            throw failure
        } finally {
            tracing.set(false); tracer.join(1_000)
            record.put("phaseChanges", JSONArray(phaseChanges.toList()))
            record.put("httpTimings", JSONArray(httpEvents.toList()))
            record.put("phase", engine.phase).put("failureType", engine.failureType)
            record.put("laterHttpCode", engine.laterHttpCode)
            record.put("publicPlayerPath", engine.publicPlayerPath).put("clientVersion", engine.clientVersion)
                .put("tokenBytes", engine.tokenByteCount)
            runCatching { com.eclipsesource.v8.V8.getV8Version() }.getOrNull()?.let { record.put("v8Version", it) }
            record.put("transportPhase", BoundProbeTransport.phase)
                .put("browserErrorCodes", engine.browserErrorCodes)
            if (!record.has("outcome")) record.put("outcome", "FAILED")
            engine.close(); client.connectionPool.evictAll()
            transport?.let { record.put("transportRestored", runCatching { it.close() }.getOrDefault(false)) }
            if (wakeLock.isHeld) wakeLock.release()
            closePlaybackProbe(activity)
            Log.i("StandaloneWebProbe", record.toString())
            // Logcat truncates long phase traces. Instrumentation status preserves
            // this sanitized report without a file or a network/token dump.
            InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                putString("standaloneWebProbeJson", record.toString())
            })
        }
    }
}
