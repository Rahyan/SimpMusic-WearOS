package com.maxrave.kotlinytmusicscraper

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.ktor.client.call.body
import com.maxrave.common.StreamHealthRegistry
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse

/** Opt-in isolated-UID transport diagnostic. Never changes radios, user apps, sessions or system volume. */
class PhysicalTransportProbeTest {
    @Test fun resolveAndReadPublicAudioOnOneExplicitTransport(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("physicalTransportProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(args.getString("expectedModel") == Build.MODEL && (Build.MODEL == "SM-R890" || Build.MODEL.startsWith("sdk_")))
        val route = checkNotNull(args.getString("route")); check(route in setOf("wifi", "bt"))
        check(!Build.MODEL.startsWith("sdk_") || route == "wifi") // Emulator reports only its virtual Wi-Fi route.
        val embeddedClient = context.applicationContext is com.maxrave.common.EmbeddedPlaybackClient
        check(!Build.MODEL.startsWith("sdk_") || embeddedClient)
        val sampleCount = args.getString("sampleCount")?.toIntOrNull() ?: 1
        check(sampleCount in 1..5)
        val shortBody = args.getString("shortBody") == "true"
        val interruptFirstReply = shortBody || args.getString("interruptFirstReply") == "true"
        if (interruptFirstReply) check(embeddedClient && sampleCount == 1 && args.getString("compareProfiles") != "true")
        val longRead = args.getString("longRead") == "true"
        val compareProfiles = args.getString("compareProfiles") == "true"
        val videos = args.getString("videoIds")?.split(',') ?: listOf("dX3k_QDnzHE")
        check(videos.isNotEmpty() && videos.size <= 3 && videos.all { it in setOf("dX3k_QDnzHE", "dQw4w9WgXcQ", "kJQP7kiw5Fk") })
        val fullRead = args.getString("fullRead") == "true"
        val decode = args.getString("decode") == "true"
        check(!decode || (Build.MODEL.startsWith("sdk_") && fullRead && longRead))
        val transport = if (route == "bt") NetworkCapabilities.TRANSPORT_BLUETOOTH else NetworkCapabilities.TRANSPORT_WIFI
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val original = manager.boundNetworkForProcess
        val callback = AtomicReference<ConnectivityManager.NetworkCallback?>()
        val wifiCallback = AtomicReference<ConnectivityManager.NetworkCallback?>()
        val record = JSONObject().put("route", route).put("model", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("embeddedClient", embeddedClient)
            .put("scope", "isolated test UID, resolver and bounded byte ranges, no audio output")
        val started = SystemClock.elapsedRealtime()
        fun phase(value: String) { record.put("phase", value); Log.i("PhysicalTransportProbe", JSONObject().put("route", route).put("phase", value).toString()) }
        try {
            if (route == "bt") {
                // Keep the existing Wi-Fi transport available for ADB without routing this test over it.
                // Neither request changes a radio setting or binds another application's process.
                phase("hold_wifi_for_adb")
                check(requestTransport(manager, NetworkCapabilities.TRANSPORT_WIFI, wifiCallback) != null) {
                    "Wi-Fi was unavailable; do not risk losing the diagnostic connection"
                }
                record.put("wifiHeldForAdb", true)
            }
            phase("request_network")
            val network = requestTransport(manager, transport, callback)
            if (network == null) record.put("outcome", "TRANSPORT_UNAVAILABLE")
            else {
                record.put("requestMs", SystemClock.elapsedRealtime() - started)
                val caps = checkNotNull(manager.getNetworkCapabilities(network))
                check(caps.hasTransport(transport) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                record.put("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                record.put("hasRouteProxy", manager.getLinkProperties(network)?.httpProxy != null)
                check(manager.bindProcessToNetwork(network)) { "The test process did not accept the requested route" }
                check(manager.boundNetworkForProcess == network)
                record.put("boundToRequestedTransport", true)
                val youtube = YouTube(context)
                val direct = if (compareProfiles) Ytmusic(context) else null
                val samples = JSONArray()
                record.put("samples", samples)
                repeat(sampleCount) { index ->
                    val sample = JSONObject().put("index", index)
                    val videoId = videos[index % videos.size]
                    sample.put("videoId", videoId)
                    samples.put(sample)
                    try {
                        check(manager.boundNetworkForProcess == network)
                        check(manager.getNetworkCapabilities(network)?.hasTransport(transport) == true)
                        phase("resolve")
                        // One fresh resolver after binding, then repeated resolutions through its warm pools.
                        val resolveStart = SystemClock.elapsedRealtime()
                        val native = if (interruptFirstReply) interruptOneGuestRead(youtube, shortBody) else null
                        val profile = if (compareProfiles && index in setOf(1, 2)) {
                            val info = org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo.ofVisionOsClient()
                            com.maxrave.kotlinytmusicscraper.models.YouTubeClient.VISIONOS.copy(
                                clientVersion = info.clientInfo.clientVersion,
                                platform = info.deviceInfo.platform,
                                osVersion = info.deviceInfo.osVersion,
                                userAgent = org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getVisionOsUserAgent(
                                    org.schabi.newpipe.extractor.localization.Localization("en", "US")),
                            )
                        } else com.maxrave.kotlinytmusicscraper.models.YouTubeClient.VISIONOS
                        sample.put("profile", if (!compareProfiles) "full-resolver" else if (index in setOf(1, 2)) "pinned-newpipe" else "existing-fallback")
                        val response = withTimeout(45_000) {
                            if (direct == null) youtube.player(videoId).getOrThrow().second
                            else direct.player(profile, videoId, null, null).body<com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse>()
                        }
                        sample.put("status", response.playabilityStatus.status)
                        sample.put("resolveMs", SystemClock.elapsedRealtime() - resolveStart)
                        if (native != null) {
                            sample.put("nativeRequests", native.get()).put("shortBody", shortBody)
                            check(native.get() == 3)
                            val web = YouTube::class.java.getDeclaredField("standaloneWebPlayerDelegate")
                                .apply { isAccessible = true }.get(youtube) as Lazy<*>
                            check(!web.isInitialized())
                            sample.put("recoveredOnNative", true)
                        }
                        val priorities = if (index % 2 == 0) listOf(140, 251, 250, 249, 139) else listOf(251, 140, 250, 249, 139)
                        val formats = response.streamingData?.adaptiveFormats.orEmpty().filter { it.isAudio && !it.url.isNullOrBlank() }
                            .filterNot { StreamHealthRegistry.isUrlBlocked(it.url) }
                            .sortedWith(compareBy<com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse.StreamingData.Format> {
                                StreamHealthRegistry.candidatePenalty(videoId, it.itag, it.url)
                            }.thenBy { priorities.indexOf(it.itag).takeIf { position -> position >= 0 } ?: Int.MAX_VALUE })
                        val format = checkNotNull(formats.firstOrNull()) { "No eligible audio format" }
                        val url = checkNotNull(format.url)
                        val uri = android.net.Uri.parse(url)
                        check(uri.scheme == "https" && uri.host.orEmpty().endsWith(".googlevideo.com"))
                        sample.put("itag", format.itag).put("client", uri.getQueryParameter("c"))
                        val preflight = YouTube::class.java.getDeclaredMethod("getGoogleVideoPreflightClient").apply { isAccessible = true }.invoke(youtube) as OkHttpClient
                        val client = preflight.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
                            .apply { if (compareProfiles) addInterceptor { chain ->
                                chain.proceed(chain.request().newBuilder().header("User-Agent", profile.userAgent).build())
                            } }
                            .callTimeout(if (fullRead) 120 else 60, TimeUnit.SECONDS).build()
                        val ranges = JSONArray()
                        sample.put("ranges", ranges)
                        var totalLength = format.contentLength
                        for (pass in 0..if (longRead) 2 else 1) {
                            val byteLimit = if (pass == 2 && fullRead) minOf(format.contentLength ?: 8L * 1024 * 1024, 8L * 1024 * 1024).toInt()
                                else if (pass == 2) 3 * 1024 * 1024 else 65_536
                            val offset = if (pass == 0) 0L else minOf(2L * 1024 * 1024, (totalLength?.minus(65_536) ?: 2L * 1024 * 1024).coerceAtLeast(0))
                            val readOffset = if (pass == 2) 0L else offset
                            phase(if (pass == 2) "continuous_read" else if (offset == 0L) "initial_range" else "later_range")
                            val before = SystemClock.elapsedRealtime()
                            val rangeSample = JSONObject().put("offset", readOffset).put("requestedBytes", byteLimit).put("bytes", 0)
                            ranges.put(rangeSample)
                            val audioFile = if (decode && pass == 2) java.io.File.createTempFile("guest-audio-", ".bin", context.cacheDir) else null
                            try { runInterruptible(Dispatchers.IO) {
                              val saved = audioFile?.outputStream()
                              try {
                                client.newCall(Request.Builder().url(url).header("Range", "bytes=$readOffset-${readOffset+byteLimit-1}").build()).execute().use { response ->
                                    val range = Regex("bytes ([0-9]+)-[0-9]+/([0-9]+)").matchEntire(response.header("Content-Range").orEmpty())
                                    val actualStart = range?.groupValues?.get(1)?.toLongOrNull()
                                    range?.groupValues?.get(2)?.toLongOrNull()?.let { totalLength = it }
                                    rangeSample.put("httpCode", response.code).put("rangeHonored", response.code == 206 && actualStart == readOffset)
                                    var bytes = 0
                                    if (response.isSuccessful) response.body?.byteStream()?.use { input ->
                                        val buffer = ByteArray(8192)
                                        while (bytes < byteLimit) {
                                            val n = input.read(buffer, 0, minOf(buffer.size, byteLimit-bytes))
                                            if (n < 0) break
                                            saved?.write(buffer, 0, n)
                                            bytes += n
                                            rangeSample.put("bytes", bytes)
                                        }
                                    }
                                    rangeSample.put("completedRequestedRead", rangeSample.getInt("bytes") == byteLimit)
                                    if (pass == 2) rangeSample.put("completeAudioFile", format.contentLength != null && rangeSample.getInt("bytes").toLong() == format.contentLength)
                                }
                              } finally { saved?.close() }
                              if (audioFile != null && rangeSample.optBoolean("completeAudioFile"))
                                  rangeSample.put("silentDecode", decodeWithoutAudioOutput(audioFile))
                            } } finally {
                                audioFile?.delete()
                                rangeSample.put("elapsedMs", SystemClock.elapsedRealtime() - before)
                            }
                        }
                        sample.put("outcome", "PROBED")
                    } catch (failure: Exception) {
                        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                        sample.put("outcome", if (failure is TimeoutCancellationException) "TIMEOUT" else "PROBE_FAILED")
                            .put("errorType", failure.javaClass.simpleName).put("causeType", failure.cause?.javaClass?.simpleName)
                    }
                    Log.i("PhysicalTransportProbe", JSONObject().put("route", route).put("sample", sample).toString())
                }
                record.put("outcome", "BATCH_COMPLETED")
            }
        } catch (failure: Exception) {
            if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
            record.put("outcome", if (failure is TimeoutCancellationException) "TIMEOUT" else "PROBE_FAILED")
                .put("errorType", failure.javaClass.simpleName).put("causeType", failure.cause?.javaClass?.simpleName)
        } finally {
            record.put("bindingRestored", runCatching { manager.bindProcessToNetwork(original) }.getOrDefault(false))
            callback.get()?.let { runCatching { manager.unregisterNetworkCallback(it) } }
            wifiCallback.get()?.let { runCatching { manager.unregisterNetworkCallback(it) } }
            record.put("totalMs", SystemClock.elapsedRealtime() - started)
            Log.i("PhysicalTransportProbe", record.toString())
        }
    }

    // Simulate losing the first successful reply after the real round trip. Only
    // this isolated player's guest downloader changes. Never mask a refusal.
    private fun interruptOneGuestRead(youtube: YouTube, shortBody: Boolean): AtomicInteger {
        val guest = (YouTube::class.java.getDeclaredField("guestPlayer\$delegate")
            .apply { isAccessible = true }.get(youtube) as Lazy<*>).value!!
        val field = guest.javaClass.getDeclaredField("downloader").apply { isAccessible = true }
        val original = field.get(guest) as Downloader
        val calls = AtomicInteger()
        field.set(guest, object : Downloader() {
            override fun execute(request: ExtractorRequest): ExtractorResponse {
                val response = original.execute(request)
                if (calls.incrementAndGet() == 1 && response.responseCode() == 200) {
                    if (shortBody) readTruncatedReply(200)
                    throw java.io.EOFException()
                }
                return response
            }
        })
        return calls
    }

    /** Decode to discarded PCM buffers: no AudioTrack, speaker, volume or headset changes. */
    private fun decodeWithoutAudioOutput(file: java.io.File): JSONObject {
        val extractor = android.media.MediaExtractor()
        var codec: android.media.MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString("mime").orEmpty().startsWith("audio/") }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = checkNotNull(format.getString("mime"))
            val decoder = android.media.MediaCodec.createDecoderByType(mime).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = android.media.MediaCodec.BufferInfo()
            var inputEnded = false
            var outputBytes = 0L
            var decodedUs = 0L
            val deadline = SystemClock.elapsedRealtime() + 8_000
            while (decodedUs < 2_000_000 && SystemClock.elapsedRealtime() < deadline) {
                if (!inputEnded) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val input = checkNotNull(decoder.getInputBuffer(index)).apply { clear() }
                        val size = extractor.readSampleData(input, 0)
                        inputEnded = size < 0
                        decoder.queueInputBuffer(index, 0, maxOf(size, 0), if (inputEnded) 0 else extractor.sampleTime,
                            if (inputEnded) android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!inputEnded) extractor.advance()
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index >= 0) {
                    outputBytes += info.size
                    decodedUs = maxOf(decodedUs, info.presentationTimeUs)
                    decoder.releaseOutputBuffer(index, false)
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            check(outputBytes > 0 && decodedUs >= 2_000_000) { "Silent decoder did not produce two seconds of audio" }
            return JSONObject().put("mime", mime).put("decoder", decoder.name).put("pcmBytes", outputBytes).put("decodedUs", decodedUs)
        } finally {
            runCatching { codec?.stop() }; codec?.release(); extractor.release()
        }
    }

    private suspend fun requestTransport(
        manager: ConnectivityManager,
        transport: Int,
        callback: AtomicReference<ConnectivityManager.NetworkCallback?>,
    ): Network? = withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { if (continuation.isActive) continuation.resume(network) }
                override fun onUnavailable() { if (continuation.isActive) continuation.resume(null) }
            }
            callback.set(listener)
            continuation.invokeOnCancellation { runCatching { manager.unregisterNetworkCallback(listener) } }
            try {
                manager.requestNetwork(NetworkRequest.Builder().addTransportType(transport)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), listener, 12_000)
            } catch (failure: Exception) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }
    }
}
