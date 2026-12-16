package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.Thumbnails
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One short-lived RPC. Never pass a session, caller-supplied URL, or playback tracking data. */
@Serializable
internal data class GuestLookup(val videoId: String, val cpn: String, val locale: YouTubeLocale) {
    init {
        require(video.matches(videoId) && nonce.matches(cpn))
        require(language.matches(locale.hl) && region.matches(locale.gl))
    }

    fun request(): ByteArray = Json.encodeToString(this).encodeToByteArray()

    private fun checked(reply: PlayerResponse): PlayerResponse {
        require(reply.playabilityStatus.status == "OK")
        val details = requireNotNull(reply.videoDetails)
        require(details.videoId == videoId)
        val data = requireNotNull(reply.streamingData)
        require(data.expiresInSeconds > 0 && data.adaptiveFormats.size in 1..12)
        for (format in data.adaptiveFormats) {
            require(format.isAudio && format.mimeType.startsWith("audio/") && format.signatureCipher == null)
            require(format.bitrate > 0 && (format.contentLength ?: 0L) > 0L)
            val url = requireNotNull(format.url?.toHttpUrlOrNull())
            require(url.isHttps && url.port == 443 && url.host.endsWith(".googlevideo.com"))
            require(url.username.isEmpty() && url.password.isEmpty() && url.encodedPath == "/videoplayback")
            require(url.queryParameterValues("cpn") == listOf(cpn) && url.queryParameterValues("c") == listOf("WEB_REMIX"))
        }
        val art = details.thumbnail.thumbnails.filter { image ->
            val url = image.url.toHttpUrlOrNull() ?: return@filter false
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                (url.host.endsWith(".ytimg.com") || url.host.endsWith(".googleusercontent.com"))
        }.take(8)
        return PlayerResponse(
            ResponseContext(serviceTrackingParams = null), PlayerResponse.PlayabilityStatus("OK", null),
            reply.playerConfig, data.copy(formats = emptyList()),
            details.copy(thumbnail = Thumbnails(art), description = null, authorAvatar = null, authorSubCount = null),
            playbackTracking = null, captions = null,
        )
    }

    fun encode(response: PlayerResponse): ByteArray =
        json.encodeToString(checked(response)).encodeToByteArray().also { require(it.size <= MAX_REPLY) }

    fun decode(bytes: ByteArray): PlayerResponse {
        require(bytes.size in 1..MAX_REPLY)
        return checked(json.decodeFromString<PlayerResponse>(bytes.decodeToString(throwOnInvalidSequence = true)))
    }

    companion object {
        const val PATH = "/simpmusic/guest-lookup/v1"
        const val CAPABILITY = "simpmusic_guest_lookup_v1"
        private const val MAX_REPLY = 64 * 1024
        private val json = Json { explicitNulls = false }
        private val video = Regex("[A-Za-z0-9_-]{11}")
        private val nonce = Regex("[A-Za-z0-9_-]{16}")
        private val language = Regex("[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8}){0,2}")
        private val region = Regex("[A-Z]{2}")

        fun parse(bytes: ByteArray): GuestLookup {
            require(bytes.size in 1..512)
            return Json.decodeFromString<GuestLookup>(bytes.decodeToString(throwOnInvalidSequence = true))
        }
    }
}
