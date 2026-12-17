package com.maxrave.kotlinytmusicscraper

import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.playbackHttpHeaders
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.utils.StandaloneWebPlayer
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse

/** Opt in on the watch alone with standaloneGuestProbe, or run pairedGuestProbe on
 * the phone and then the watch. Never play audio or change system radios. */
class GuestAssistProbeTest {
    @Test fun coldBackgroundLookup(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val standalone = args.getString("standaloneGuestProbe") == "true"
        assumeTrue(standalone || args.getString("pairedGuestProbe") == "true")
        val route = args.getString("route") ?: "bt"
        require(route == "bt" || (standalone && route == "wifi"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(args.getString("expectedModel") == Build.MODEL)
        val app = context.applicationContext as IsolatedPlaybackTestApplication
        val cache = File(context.cacheDir, "guest-public-player")
        cache.listFiles()?.filter { it.isFile && it.extension == "player" }?.forEach { check(it.delete()) }
        if (args.getString("device") == "phone") {
            check(!standalone)
            check(!app.packageManager.hasSystemFeature("android.hardware.type.watch"))
            return@runBlocking
        }
        check(args.getString("device") == "watch" && app.packageManager.hasSystemFeature("android.hardware.type.watch"))
        val activity = openPlaybackProbe()
        val report = JSONObject()
        val client = OkHttpClient()
        var transport: BoundProbeTransport? = null
        try {
            transport = if (route == "wifi") BoundProbeTransport.wifi(context) else BoundProbeTransport.bluetooth(context)
            transport.checkBound()
            app.bluetoothHelp = !standalone
            report.put("standalone", standalone).put("route", route)
            val fault = args.getString("fault") ?: "dropped"
            require(fault in listOf("dropped", "stalled", "none"))
            report.put("fault", fault)
            if (args.getString("slowUnavailable") == "true") {
                require(standalone && fault == "stalled")
                // Hold only the test preference lookup. No capability or phone request.
                app.unavailableDelayMs = 3_500L
                report.put("unavailableDelayMs", app.unavailableDelayMs)
            }
            val youtube = YouTube(context)
            youtube.locale = YouTubeLocale(gl = "US", hl = "en")
            val calls = AtomicInteger()
            val started = SystemClock.elapsedRealtime()
            fun elapsed() = SystemClock.elapsedRealtime() - started
            val guest = (YouTube::class.java.getDeclaredField("guestPlayer\$delegate")
                .apply { isAccessible = true }.get(youtube) as Lazy<*>).value!!
            val field = guest.javaClass.getDeclaredField("downloader").apply { isAccessible = true }
            val original = field.get(guest) as Downloader
            field.set(guest, object : Downloader() {
                override fun execute(request: ExtractorRequest): ExtractorResponse {
                    val step = calls.incrementAndGet()
                    if (fault == "stalled" && step == 1) {
                        report.put("nativeMs", elapsed())
                        try {
                            Thread.sleep(25_000)
                        } catch (_: InterruptedException) {
                            throw java.io.InterruptedIOException("Stalled request cancelled")
                        }
                        throw IOException("Exercise delayed assist")
                    }
                    val reply = original.execute(request)
                    // Charge the real native round trips. Discard only a successful second reply.
                    if (fault == "dropped" && step == 2 && reply.responseCode() == 200) {
                        report.put("nativeMs", elapsed())
                        throw IOException("Exercise cold fallback")
                    }
                    return reply
                }
            })
            val id = "dX3k_QDnzHE"
            val delegate = YouTube::class.java.getDeclaredField("standaloneWebPlayerDelegate")
                .apply { isAccessible = true }.get(youtube) as Lazy<*>
            val tracing = AtomicBoolean(standalone && args.getString("trace") == "true")
            val phases = org.json.JSONArray()
            val sampler = if (tracing.get()) Thread({
                var previous = ""
                while (tracing.get()) {
                    val phase = if (delegate.isInitialized()) (delegate.value as StandaloneWebPlayer).phase else "native"
                    if (previous != phase) {
                        phases.put(JSONObject().put("name", phase).put("ms", elapsed()))
                        previous = phase
                    }
                    Thread.sleep(40)
                }
            }, "watch-lookup-profile").apply { start() } else null
            val response = try {
                youtube.player(id).getOrThrow().second.also { report.put("resolvedMs", elapsed()) }
            } finally {
                tracing.set(false)
                sampler?.join()
                if (sampler != null) report.put("phases", phases)
            }
            assertEquals(id, response.videoDetails?.videoId)
            val local = delegate.value as StandaloneWebPlayer
            assertEquals(route == "bt", local.usesBluetoothInternet())
            if (standalone && fault != "none") {
                assertFalse(local.reusedPublicPlayer)
                report.put("publicCacheHit", local.reusedPublicPlayer)
            }
            report.put("localPhase", local.phase)
            val format = requireNotNull(response.streamingData).adaptiveFormats.first { it.itag == 140 }
            val url = requireNotNull(format.url)
            val headers = playbackHttpHeaders(android.net.Uri.parse(url).getQueryParameter("c"))
            if (standalone && fault != "none") {
                val before = elapsed()
                assertTrue(youtube.preflightGoogleVideoOrTrue(url, id))
                report.put("selectedFormatCheckMs", elapsed() - before)
            }
            for (offset in listOf(0, 2_097_152)) {
                val range = "$offset-${offset + 65_535}"
                val request = Request.Builder().url(url).header("User-Agent", headers.userAgent)
                    .apply {
                        headers.origin?.let { header("Origin", it) }
                        headers.referer?.let { header("Referer", it) }
                    }
                    .header("Range", "bytes=$range").build()
                client.newCall(request).execute().use { reply ->
                    assertEquals(206, reply.code)
                    assertEquals("bytes $range", reply.header("Content-Range")?.substringBefore('/'))
                    assertEquals(65_536, checkNotNull(reply.body).bytes().size)
                }
                transport.checkBound()
                report.put(if (offset == 0) "first64KiBMs" else "late64KiBMs", elapsed())
            }
            if (fault != "none") assertTrue(report.has("nativeMs"))
            if (fault != "none") {
                assertEquals(if (standalone || args.getString("expectLocal") == "true") "later_range" else "idle", local.phase)
            }
        } finally {
            app.bluetoothHelp = false
            app.unavailableDelayMs = 0L
            transport?.let { report.put("restored", it.close()) }
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            closePlaybackProbe(activity)
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("pairedTiming", report.toString()) })
            if (transport != null) assertTrue(report.getBoolean("restored"))
        }
    }
}
