package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.Thumbnail
import com.maxrave.kotlinytmusicscraper.models.Thumbnails
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.kotlinytmusicscraper.utils.GuestLookup
import com.maxrave.kotlinytmusicscraper.utils.verifiedReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GuestAssistProtocolTest {
    private val query = GuestLookup("a_bcdef1234", "0123456789abcdef", YouTubeLocale("CA", "en-CA"))
    private val source = "https://media.googlevideo.com/videoplayback?c=WEB_REMIX&cpn=${query.cpn}"
    private val format = PlayerResponse.StreamingData.Format(
        140, source, "audio/mp4", 128_000, null, null, 4_000_000, "tiny", null, null, null,
        null, null, 44_100, 2, null, null, null,
    )
    private val track = PlayerResponse.VideoDetails(
        query.videoId, "Song", "Artist", "channel", "private-avatar", null, "240", null, null,
        Thumbnails(listOf(Thumbnail("https://i.ytimg.com/image", 480, 480), Thumbnail("https://example.org/private", 3, 3))),
        "private-description",
    )
    private val response = PlayerResponse(
        ResponseContext("private-visitor", null), PlayerResponse.PlayabilityStatus("OK", null), null,
        PlayerResponse.StreamingData(listOf(format), listOf(format), 300), track,
        PlayerResponse.PlaybackTracking(null, null, PlayerResponse.PlaybackTracking.AtrUrl("private-tracking")), null,
    )

    private fun rejects(action: () -> Any) {
        try {
            action()
            fail("Invalid guest payload was accepted")
        } catch (_: IllegalArgumentException) {
            // Expected parse or policy rejection.
        }
    }

    @Test fun requestIsBoundedAndDisallowsExtraFields() {
        val bytes = query.request()
        assertEquals(query, GuestLookup.parse(bytes))
        rejects { GuestLookup.parse(ByteArray(513)) }
        rejects { GuestLookup.parse((bytes.decodeToString().dropLast(1) + ",\"cookie\":\"x\"}").encodeToByteArray()) }
        rejects { GuestLookup.parse(bytes.decodeToString().replace(query.videoId, "wrong").encodeToByteArray()) }
        rejects { query.copy(locale = query.locale.copy(hl = "en?incorrect")) }
        rejects { query.copy(cpn = "invalid") }
    }

    @Test fun stripsPrivateMetadataAndRetainsAudioAndArtwork() {
        val bytes = query.encode(response)
        assertFalse(bytes.decodeToString().contains("private"))
        val decoded = query.decode(bytes)
        assertEquals(listOf(format), decoded.streamingData?.adaptiveFormats)
        assertEquals(480, decoded.videoDetails?.thumbnail?.thumbnails?.single()?.width)
        assertTrue(decoded.streamingData?.formats.isNullOrEmpty())
        assertNull(decoded.playbackTracking)
        assertNull(decoded.responseContext.visitorData)
    }

    @Test fun latePhoneReplySkipsNetworkWorkAfterAnOptOut() = runBlocking {
        var enabled = false
        var verifications = 0
        val bytes = query.encode(response)
        assertNull(query.verifiedReply(bytes, { enabled }) { verifications++ })
        assertEquals(0, verifications)
        enabled = true
        assertNull(query.verifiedReply(bytes, { enabled }) { verifications++; enabled = false })
        assertEquals(1, verifications)
        enabled = true
        assertEquals(query.decode(bytes), query.verifiedReply(bytes, { enabled }) { verifications++ })
        assertEquals(2, verifications)
    }

    @Test fun failsClosedForMismatchedReplies() {
        val bytes = query.encode(response)
        rejects { query.copy(videoId = "b_bcdef1234").decode(bytes) }
        rejects { query.copy(cpn = "0123456789abcdeg").decode(bytes) }
        rejects { query.decode(ByteArray(65_537)) }
        rejects { query.decode(byteArrayOf()) }
        rejects { query.encode(response.copy(playabilityStatus = PlayerResponse.PlayabilityStatus("ERROR", null))) }
        rejects { query.encode(response.copy(streamingData = null)) }
    }

    @Test fun rejectsAlteredAudioOriginsOrDuplicateParametersOnReceipt() {
        val payload = query.encode(response).decodeToString()
        assertTrue(source in payload)
        listOf(
            source.replace("https:", "http:"),
            source.replace(".com/", ".com.attacker.invalid/"),
            source.replace(".com/", ".com:444/"),
            source.replace("media.", "user@media."),
            source.replace("/videoplayback", "/other"),
            source.replace("WEB_REMIX", "OTHER"),
            "$source&cpn=${query.cpn}",
        ).forEach { invalid -> rejects { query.decode(payload.replace(source, invalid).encodeToByteArray()) } }
    }
}
