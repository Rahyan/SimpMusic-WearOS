package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.kotlinytmusicscraper.utils.responseWithExtractedStreams
import com.maxrave.kotlinytmusicscraper.utils.pickPlayerCandidate
import com.maxrave.kotlinytmusicscraper.utils.probeCandidates
import org.junit.Assert.*
import org.junit.Test

class ExtractedStreamsTest {
    private val unavailable = PlayerResponse(ResponseContext(serviceTrackingParams = null),
        PlayerResponse.PlayabilityStatus("ERROR", "This video is unavailable"),
        playerConfig = null, streamingData = null, videoDetails = null, playbackTracking = null, captions = null)
    private fun audio(url: String?) = PlayerResponse.StreamingData.Format(
        itag = 251, url = url, mimeType = "audio/webm", bitrate = 128000,
        width = null, height = null, contentLength = 4000000, quality = "tiny", fps = null,
        qualityLabel = null, averageBitrate = 128000, audioQuality = "AUDIO_QUALITY_MEDIUM",
        approxDurationMs = "210000", audioSampleRate = 48000, audioChannels = 2,
        loudnessDb = null, lastModified = null, signatureCipher = null)

    @Test fun successfulVideoCannotMaskRejectedAudioInTheEmbeddedPlayer() {
        val track = audio("https://example.test/rejected-audio")
        val video = track.copy(itag = 18, url = "https://example.test/video", mimeType = "video/mp4", width = 640)
        val data = PlayerResponse.StreamingData(listOf(video), listOf(track, video), 300)
        val requested = mutableListOf<Int?>()
        val result = pickPlayerCandidate("audio-recovery", data.probeCandidates(audioOnly = true), 7) {
            requested.add(it.itag)
            it.itag == video.itag
        }
        assertNull(result)
        assertEquals(listOf(251), requested)
        assertEquals(listOf(251, 18), data.probeCandidates(audioOnly = false).map { it.itag })
        assertTrue(PlayerResponse.StreamingData(null, listOf(video), 300).probeCandidates(audioOnly = true).isEmpty())
    }

    @Test fun audioPriorityIncludesRegularAndAdaptiveFormatsWithoutDuplicateUrls() {
        val aac = audio("https://example.test/aac").copy(itag = 140)
        val opus = audio("https://example.test/opus")
        val data = PlayerResponse.StreamingData(listOf(aac, opus), listOf(audio(null), opus), 300)
        assertEquals(listOf(251, 140), data.probeCandidates(audioOnly = true).map { it.itag })
    }

    @Test fun independentExtractionRecoversWhenPlayerHasNoFormats() {
        val result = responseWithExtractedStreams(unavailable, listOf(audio("https://example.test/audio")))!!
        assertEquals("OK", result.playabilityStatus.status)
        assertEquals(251, result.streamingData!!.adaptiveFormats.single().itag)
        assertTrue(result.streamingData.adaptiveFormats.single().isAudio)
        assertEquals(4000000L, result.streamingData.adaptiveFormats.single().contentLength)
    }
    @Test fun emptyOrMissingUrlsCannotTurnFailureIntoSuccess() {
        assertNull(responseWithExtractedStreams(unavailable, emptyList()))
        assertNull(responseWithExtractedStreams(unavailable, listOf(audio(null), audio(""))))
    }
}
