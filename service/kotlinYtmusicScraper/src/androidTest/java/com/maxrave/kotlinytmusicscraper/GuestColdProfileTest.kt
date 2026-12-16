package com.maxrave.kotlinytmusicscraper

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.playbackHttpHeaders
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.utils.PublicPlayerCache
import com.maxrave.kotlinytmusicscraper.utils.StandaloneWebPlayer
import com.maxrave.kotlinytmusicscraper.utils.GuestPageReader
import com.maxrave.kotlinytmusicscraper.utils.GuestWebContext
import com.maxrave.kotlinytmusicscraper.utils.GuestBrowserPage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Profiles the shipping standalone provider without changing its phase/worker implementation. */
class GuestColdProfileTest {
    @Test fun measureColdWarmAndPublicCacheRestarts(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("guestColdProfile") == "true")
        val route = args.getString("route") ?: "default"
        require(route == "default" || route == "bt")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(Build.MODEL == "SM-R890" && args.getString("expectedModel") == Build.MODEL)
        val network = context.getSystemService(ConnectivityManager::class.java)
        fun defaultTransport(): String {
            val caps = network.getNetworkCapabilities(network.activeNetwork) ?: return "unknown"
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "bluetooth"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "other"
            }
        }
        com.maxrave.kotlinytmusicscraper.utils.NewPipeUtils(com.maxrave.kotlinytmusicscraper.utils.NewPipeDownloaderImpl(null))
        val record = JSONObject().put("scope", "shipping guest provider phase wall/process CPU profile; no audio output or private session")
        record.put("route", route)
        val samples = JSONArray(); record.put("samples", samples)
        val phases = java.util.concurrent.ConcurrentLinkedQueue<JSONObject>()
        val tracing = AtomicBoolean(true)
        val sampleIndex = AtomicInteger(-1)
        val active = AtomicReference<StandaloneWebPlayer?>()
        val start = SystemClock.elapsedRealtime()
        val cpu = Process.getElapsedCpuTime()
        val tracer = Thread({
            var previous = ""
            while (tracing.get()) {
                val phase = "${sampleIndex.get()}:${active.get()?.phase}"
                if (phase != previous) {
                    phases.add(JSONObject().put("phase", phase).put("wallMs", SystemClock.elapsedRealtime()-start)
                        .put("processCpuMs", Process.getElapsedCpuTime()-cpu))
                    previous = phase
                }
                Thread.sleep(25)
            }
        }, "guest-cold-phase-profile").apply { start() }
        val wake = context.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SimpMusic:isolatedGuestColdProfile")
        wake.acquire(4*60_000L)
        val activity = openPlaybackProbe()
        val transfers = java.util.concurrent.ConcurrentLinkedQueue<JSONObject>()
        fun newEngine(): StandaloneWebPlayer = StandaloneWebPlayer(context).also { instance ->
            val field = instance.javaClass.getDeclaredField("http").apply { isAccessible = true }
            val http = field.get(instance) as OkHttpClient
            field.set(instance, http.newBuilder().eventListenerFactory { call ->
                val url = call.request().url
                val name = when {
                    url.encodedPath.startsWith("/s/player/") -> "script"
                    url.host == "www.youtube.com" && url.encodedPath == "/" -> "page"
                    url.host == "music.youtube.com" -> "metadata"
                    call.request().header("Range") != null -> "audio"
                    else -> "setup"
                }
                object : okhttp3.EventListener() {
                    private val row = JSONObject().put("kind", name).put("index", sampleIndex.get())
                    private fun stamp(key: String) { row.put(key, SystemClock.elapsedRealtime() - start) }
                    override fun callStart(call: okhttp3.Call) = stamp("beginMs")
                    override fun responseHeadersEnd(call: okhttp3.Call, response: okhttp3.Response) {
                        stamp("headersMs")
                        row.put("httpCode", response.code)
                        row.put("encoding", response.header("Content-Encoding") ?: "identity")
                        response.header("Content-Length")?.toLongOrNull()?.let { row.put("contentLength", it) }
                    }
                    override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) {
                        stamp("failedMs")
                        transfers.add(row.put("errorType", ioe.javaClass.simpleName))
                    }
                    override fun responseBodyEnd(call: okhttp3.Call, byteCount: Long) { row.put("bytes", byteCount) }
                    override fun callEnd(call: okhttp3.Call) {
                        stamp("endMs")
                        transfers.add(row)
                    }
                }
            }.build())
        }
        var engine = newEngine()
        active.set(engine)
        val client = OkHttpClient.Builder().callTimeout(25, java.util.concurrent.TimeUnit.SECONDS).build()
        var transport: BoundProbeTransport? = null
        try {
            // Bind only this test process. Exclude route setup from the provider timer.
            if (route == "bt") {
                transport = BoundProbeTransport.bluetooth(context)
                record.put("boundTransport", "BLUETOOTH").put("wifiHeldForAdb", true)
            }
            var firstPlayer: String? = null
            for ((index, id) in listOf("dX3k_QDnzHE", "dQw4w9WgXcQ", "dX3k_QDnzHE").withIndex()) {
                if (index == 2) {
                    engine.close()
                    engine = newEngine()
                    active.set(engine)
                }
                transport?.checkBound()
                sampleIndex.set(index)
                val sample = JSONObject().put("index", index).put("videoId", id)
                    .put("defaultTransportBefore", defaultTransport())
                val begin = SystemClock.elapsedRealtime()
                val beginCpu = Process.getElapsedCpuTime()
                sample.put("pssBeforeKb", Debug.getPss())
                samples.put(sample)
                val response = engine.player(id, "coldProfileFixture", YouTubeLocale(gl="US", hl="en"), "owned-watch-profile")
                sample.put("resolveMs", SystemClock.elapsedRealtime()-begin).put("processCpuMs", Process.getElapsedCpuTime()-beginCpu)
                    .put("pssAfterKb", Debug.getPss()).put("publicCacheHit", engine.reusedPublicPlayer)
                    .put("contextRefreshes", engine.contextRefreshCount).put("lateHttpCode", engine.laterHttpCode)
                transport?.checkBound()
                val player = checkNotNull(engine.publicPlayerPath)
                sample.put("playerPathDigest", PublicPlayerCache.digest(player.toByteArray()).take(16))
                if (index == 0) {
                    assertFalse("Measure first-use resolution with an empty cache", engine.reusedPublicPlayer)
                    firstPlayer = player
                }
                val format = checkNotNull(response.streamingData).adaptiveFormats.first { it.itag == 140 }
                val url = checkNotNull(format.url)
                val headers = playbackHttpHeaders(android.net.Uri.parse(url).getQueryParameter("c"))
                val request = Request.Builder().url(url).header("User-Agent", headers.userAgent)
                    .header("Origin", checkNotNull(headers.origin)).header("Referer", checkNotNull(headers.referer))
                fun readRange(range: String): Int =
                    client.newCall(request.header("Range", "bytes=$range").build()).execute().use { reply ->
                        assertEquals(206, reply.code)
                        assertEquals("bytes $range", reply.header("Content-Range")?.substringBefore('/'))
                        checkNotNull(reply.body).bytes().size.also { assertEquals(65_536, it) }
                    }
                sample.put("initialBytes", readRange("0-65535"))
                    .put("initial64KiBMs", SystemClock.elapsedRealtime() - begin)
                    .put("independentBytesAt2MiB", readRange("2097152-2162687"))
                    .put("defaultTransportAfter", defaultTransport())
                transport?.checkBound()
                if (index == 2) {
                    // A different public script must miss even when the original entry is intact.
                    val samePlayer = player == firstPlayer
                    sample.put("samePublicPlayer", samePlayer)
                    val runtime = listOf("solver-polyfill.js", "solver-lib.js", "solver-host.js", "solver-core.js")
                        .joinToString("\u0000") { name ->
                            context.assets.open("standalone-player/$name").bufferedReader().use { it.readText() }
                        }
                    val digest = PublicPlayerCache.digest(runtime.toByteArray())
                    assertEquals("Cache key must match the installed assets", digest, BuildConfig.GUEST_RUNTIME_SHA256)
                    val stored = PublicPlayerCache(java.io.File(context.cacheDir, "guest-public-player"), digest)
                    assertNotNull("The first decoder must still be readable", stored.get("https://www.youtube.com$firstPlayer"))
                    if (!samePlayer) assertNotNull("The current decoder must be readable", stored.get("https://www.youtube.com$player"))
                    assertEquals("Only the same public file may reuse the first decoder", samePlayer, engine.reusedPublicPlayer)
                    if (args.getString("resetProfileCache") == "true") {
                        // Only the two public files created in the isolated test package.
                        stored.remove("https://www.youtube.com$firstPlayer")
                        if (!samePlayer) stored.remove("https://www.youtube.com$player")
                    }
                }
            }
            // Benchmark after the real cold requests, so it cannot warm their parsers/classes.
            if (args.getString("skipPageBenchmark") != "true") {
                record.put("pageReaderBenchmarks", benchmarkPageReader())
            }
            if (args.getString("guestDomBenchmark") == "true") {
                engine.close()
                record.put("domBenchmarks", benchmarkDom(context))
            }
            record.put("outcome", if (engine.reusedPublicPlayer) "GUEST_COLD_WARM_AND_CACHE_PROFILE_PASSED"
                else "GUEST_COLD_WARM_AND_CHANGED_PLAYER_PASSED")
        } catch (failure: Throwable) {
            record.put("errorType", failure.javaClass.simpleName).put("failedPhase", engine.phase)
                .put("providerFailureType", engine.failureType).put("outcome", "FAILED")
            throw failure
        } finally {
            transport?.let { record.put("transportRestored", it.close()) }
            tracing.set(false); tracer.join(1_000)
            record.put("endMs", SystemClock.elapsedRealtime()-start).put("endProcessCpuMs", Process.getElapsedCpuTime()-cpu)
            engine.close(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
            if (wake.isHeld) wake.release()
            closePlaybackProbe(activity)
            record.put("phases", JSONArray(phases.toList()))
            record.put("transfers", JSONArray(transfers.toList()))
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("standaloneWebProbeJson", record.toString())
            })
            android.util.Log.i("GuestColdProfile", record.toString())
            if (transport != null) assertTrue("Restore process binding", record.getBoolean("transportRestored"))
        }
    }

    private suspend fun benchmarkDom(context: android.content.Context): JSONArray {
        val baseline = java.io.File(context.getExternalFilesDir(null), "jsdom-baseline.js").readText()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(baseline.toByteArray())
            .joinToString("") { "%02x".format(it) }
        check(digest == "1af014722c187fc7d907f23e7cec56dc684b132588a1f81f0eccc3b570688510")
        fun asset(name: String) = context.assets.open("standalone-player/$name").bufferedReader().use { it.readText() }
        val candidate = asset("jsdom.js")
        val environment = asset("environment.js")
        val browser = asset("browser.js")
        val rows = JSONArray()
        var expected: String? = null
        for (original in listOf(true, false, false, true)) {
            val row = com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.run(25_000) {
                val vm = com.eclipsesource.v8.V8.createV8Runtime()
                val guard = com.liskovsoft.googlecommon.common.js.BoundedV8Execution(vm, 20_000)
                val cancellation = com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.onCancel(guard::cancel)
                try {
                    vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, _ -> SystemClock.elapsedRealtime().toDouble() }, "__clock")
                    vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values -> android.util.Base64.encodeToString(
                        values.getString(0).toByteArray(Charsets.ISO_8859_1), android.util.Base64.NO_WRAP) }, "__btoa")
                    vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values -> String(android.util.Base64.decode(
                        values.getString(0), android.util.Base64.DEFAULT), Charsets.ISO_8859_1) }, "__atob")
                    vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values -> "x".repeat(values.getInteger(0).also { require(it in 0..65_536) }) }, "__random")
                    vm.executeVoidScript(environment)
                    val start = SystemClock.elapsedRealtime(); val cpu = Process.getElapsedCpuTime()
                    vm.executeVoidScript(if (original) baseline else candidate)
                    val loadMs = SystemClock.elapsedRealtime()-start
                    vm.executeVoidScript(browser)
                    val elapsed = SystemClock.elapsedRealtime()-start; val usedCpu = Process.getElapsedCpuTime()-cpu
                    val shape = vm.executeStringScript("JSON.stringify(['Node','Element','Document','HTMLDocument','Navigator','HTMLCanvasElement','Storage'].map(function(k){return [k,window[k].name,Object.getOwnPropertyNames(window[k].prototype).sort()]}))")
                    if (expected == null) expected = shape else assertEquals(expected, shape)
                    JSONObject().put("baseline", original).put("loadMs", loadMs).put("windowMs", elapsed).put("processCpuMs", usedCpu)
                } finally { cancellation.close(); guard.close(); vm.release(false) }
            }
            rows.put(row)
        }
        return rows
    }

    private fun benchmarkPageReader(): JSONArray {
        val rows = JSONArray()
        val fixture = ("""ytcfg.set({"EVENT_ID":"fixture","VISITOR_DATA":"guest","INNERTUBE_CONTEXT_CLIENT_VERSION":"1.fixture","PLAYER_JS_URL":"/s/player/fixture/base.js"});""" +
            "x".repeat(4_000_000) + "window.ytAtN({R:'original fixture'});" + "x".repeat(100_000)).toByteArray()
        for (legacy in listOf(true, false, false, true)) {
            val started = SystemClock.elapsedRealtime()
            val cpuStarted = Process.getElapsedCpuTime()
            val allocated = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
            val page = java.io.ByteArrayInputStream(fixture).use {
                if (legacy) legacyRead(it) else GuestPageReader.read(it, 5_000_000)
            }
            assertEquals("{R:'original fixture'}", page.browser.challengeLiteral)
            assertEquals("guest", page.context.visitor)
            rows.put(JSONObject().put("legacy", legacy).put("wallMs", SystemClock.elapsedRealtime()-started)
                .put("cpuMs", Process.getElapsedCpuTime()-cpuStarted)
                .put("allocatedBytes", allocated?.let { (Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: it)-it }))
        }
        return rows
    }

    /** Exact old prefix-decoding loop, retained only as the opt-in allocation benchmark. */
    private fun legacyRead(input: java.io.InputStream): GuestPageReader.Page {
        val body = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var next = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            body.write(buffer, 0, count)
            if (body.size() >= next) {
                val prefix = body.toString(Charsets.UTF_8.name())
                if (prefix.contains("window.ytAtN")) {
                    return GuestPageReader.Page(GuestWebContext.parse(prefix), GuestBrowserPage.parse(prefix), body.size())
                }
                next = body.size()+65_536
            }
        }
        error("Original benchmark fixture was incomplete")
    }
}
