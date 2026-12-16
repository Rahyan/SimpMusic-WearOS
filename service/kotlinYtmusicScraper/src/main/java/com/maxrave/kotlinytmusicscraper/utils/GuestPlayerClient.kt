package com.maxrave.kotlinytmusicscraper.utils

import com.grack.nanojson.JsonWriter
import com.maxrave.common.StreamResolutionException
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import kotlinx.serialization.json.Json
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.utils.JsonUtils

/** Guest-only playback. Uses the pinned extractor's complete native request profile, without
 * fetching WEB metadata, next/related items, subtitles or thumbnails before starting the audio. */
internal class GuestPlayerClient(
    private val downloader: Downloader,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val decodeUrl: (PlayerResponse.StreamingData.Format, String) -> String?,
) {
    private data class Key(val route: String, val locale: YouTubeLocale)
    private data class Session(val visitor: String, val expiresAt: Long)
    @Volatile private var sessions = LinkedHashMap<Key, Session>()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    // These two posts only read guest metadata. Reuse the exact request once when
    // a socket breaks early, inside the original deadline. No retry for server replies,
    // timeouts, DNS, TLS, a changed context, or a second failure in the same lookup.
    private inner class Lookup {
        private val started = nowMs()
        private val initialSessions = sessions
        private var retried = false

        fun read(url: String, headers: Map<String, List<String>>, body: ByteArray): Response {
            fun send(): Response {
                BlockingExtraction.ensureActive()
                return downloader.postWithContentTypeJson(url, headers, body)
            }
            return try {
                send()
            } catch (failure: IOException) {
                BlockingExtraction.ensureActive()
                val disconnected = failure.javaClass == SocketException::class.java || failure is EOFException ||
                    (failure.javaClass == IOException::class.java && failure.cause is EOFException)
                if (!disconnected || retried || initialSessions !== sessions || nowMs() - started !in 0L..2_500L) throw failure
                retried = true
                send()
            }
        }
    }

    private fun visitor(lookup: Lookup, key: Key, info: InnertubeClientRequestInfo, headers: Map<String, List<String>>): String {
        val snapshot = sessions
        return synchronized(snapshot) {
            snapshot[key]?.takeIf { it.expiresAt > nowMs() }?.let { return it.visitor }
            val body = JsonWriter.string(YoutubeParsingHelper.prepareJsonBuilder(
                localization(key.locale), ContentCountry(key.locale.gl), info, null).done()).toByteArray()
            val response = lookup.read(
                YoutubeParsingHelper.YOUTUBEI_V1_URL + "visitor_id?prettyPrint=false", headers, body)
            if (response.responseCode() != 200) throw IOException("Guest context request failed")
            val value = JsonUtils.toJsonObject(response.responseBody()).getObject("responseContext").getString("visitorData")
                ?.takeIf { it.isNotBlank() && it.length <= 16_384 } ?: throw IOException("Guest context was missing")
            if (snapshot !== sessions) throw IOException("Guest context changed during initialization")
            snapshot.entries.removeAll { it.value.expiresAt <= nowMs() }
            while (snapshot.size >= 4) snapshot.remove(snapshot.keys.first())
            snapshot[key] = Session(value, nowMs() + 20 * 60_000)
            value
        }
    }

    // Settings changes must not block the UI behind an in-flight network request.
    fun clear() { sessions = LinkedHashMap() }

    suspend fun player(videoId: String, cpn: String, locale: YouTubeLocale, route: String): PlayerResponse =
        BlockingExtraction.run {
            val lookup = Lookup()
            val key = Key(route, locale)
            val info = InnertubeClientRequestInfo.ofVisionOsClient()
            val headers = mapOf("User-Agent" to listOf(com.maxrave.common.PlaybackUserAgents.VISIONOS),
                "X-Goog-Api-Format-Version" to listOf("2"))
            info.clientInfo.visitorData = visitor(lookup, key, info, headers)
            val body = JsonWriter.string(YoutubeParsingHelper.prepareJsonBuilder(
                localization(locale), ContentCountry(locale.gl), info, null)
                .value("videoId", videoId).value("cpn", cpn)
                .value("contentCheckOk", true).value("racyCheckOk", true).done()).toByteArray()
            val response = lookup.read(
                YoutubeParsingHelper.YOUTUBEI_V1_GAPIS_URL + "player?prettyPrint=false&t=" +
                    YoutubeParsingHelper.generateTParameter() + "&id=" + videoId, headers, body)
            if (response.responseCode() != 200) throw IOException("Guest player request failed")
            val parsed = json.decodeFromString<PlayerResponse>(response.responseBody())
            playerAccessFailure(parsed.playabilityStatus.status, parsed.playabilityStatus.reason)?.let { reason ->
                // An explicit refusal invalidates this guest context, without spinning through new
                // identities in the same lookup. Another provider can still recover this recording.
                if (reason == com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED) {
                    val snapshot = sessions
                    synchronized(snapshot) { snapshot.remove(key) }
                }
                throw StreamResolutionException(reason)
            }
            if (parsed.videoDetails?.videoId != videoId) throw IOException("Guest player returned a different recording")
            val data = parsed.streamingData ?: return@run parsed
            val decoded = mutableMapOf<String, String?>()
            fun format(value: PlayerResponse.StreamingData.Format): PlayerResponse.StreamingData.Format {
                val source = value.url ?: value.signatureCipher ?: return value
                val url = decoded.getOrPut(source) { decodeUrl(value, videoId) }
                return value.copy(url = url?.let { it + "&cpn=" + cpn }, signatureCipher = null)
            }
            parsed.copy(streamingData = data.copy(formats = data.formats?.map(::format),
                adaptiveFormats = data.adaptiveFormats.map(::format)))
        }

    private fun localization(locale: YouTubeLocale) = Localization(locale.hl.substringBefore('-'), locale.gl)
}
