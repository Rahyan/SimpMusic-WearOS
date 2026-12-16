package com.maxrave.kotlinytmusicscraper

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/** One opt-in guest metadata/range diagnostic. It does not play audio or establish playback reliability. */
class LiveGuestProbeDiagnosticTest {
    @Test fun inspectOnePublicRecordingWithoutSavingStreamUrls(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGuestProbe") == "true")
        val context = instrumentation.targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test" && android.os.Build.MODEL.startsWith("sdk_"))
        val record = JSONObject().put("scope", "one guest NewPipe provider, not full player playback").put("videoId", "dX3k_QDnzHE")
        try {
            val youtube = YouTube(context)
            val seed = PlayerResponse(responseContext = ResponseContext(serviceTrackingParams = null),
                playabilityStatus = PlayerResponse.PlayabilityStatus("UNPLAYABLE", null), playerConfig = null,
                streamingData = null, videoDetails = null, playbackTracking = null, captions = null)
            val start = SystemClock.elapsedRealtime()
            val response = withTimeout(60_000) { youtube.newPipePlayer("dX3k_QDnzHE", seed) }
            record.put("metadataMs", SystemClock.elapsedRealtime() - start)
            val format = response?.streamingData?.adaptiveFormats?.firstOrNull { it.isAudio && !it.url.isNullOrBlank() }
            if (format == null) record.put("outcome", "NO_AUDIO_URL")
            else {
                val url = checkNotNull(format.url)
                val host = Uri.parse(url).host.orEmpty()
                check(host == "googlevideo.com" || host.endsWith(".googlevideo.com"))
                val client = YouTube::class.java.getDeclaredMethod("getGoogleVideoPreflightClient").apply { isAccessible = true }.invoke(youtube) as OkHttpClient
                suspend fun status(value: String): Int = withTimeout(10_000) { runInterruptible(Dispatchers.IO) {
                    client.newCall(Request.Builder().url(value).header("Range", "bytes=0-0").build()).execute().use { it.code }
                } }
                val originalCode = status(url)
                record.put("originalHttpCode", originalCode).put("client", Uri.parse(url).getQueryParameter("c"))
                    .put("itag", format.itag).put("hasN", !Uri.parse(url).getQueryParameter("n").isNullOrBlank())
                if (InstrumentationRegistry.getArguments().getString("compareLegacyN") == "true" && !Uri.parse(url).getQueryParameter("n").isNullOrBlank()) {
                    val legacyStart = SystemClock.elapsedRealtime()
                    val changed = withTimeout(20_000) { runInterruptible(Dispatchers.IO) {
                        YouTube::class.java.getDeclaredMethod("fixThrottlingParamOrSelf", String::class.java)
                            .apply { isAccessible = true }.invoke(youtube, url) as String
                    } }
                    record.put("legacyDecodeMs", SystemClock.elapsedRealtime() - legacyStart).put("legacyUrlChanged", changed != url)
                        .put("legacyHttpCode", if (changed == url) originalCode else status(changed))
                }
                record.put("outcome", "PROBED")
            }
        } catch (failure: Exception) {
            if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
            record.put("outcome", if (failure is TimeoutCancellationException) "TIMEOUT" else "PROVIDER_DIAGNOSTIC_FAILED")
                .put("errorType", failure.javaClass.simpleName)
        }
        Log.i("LiveGuestProbeDiagnostic", record.toString())
    }
}
