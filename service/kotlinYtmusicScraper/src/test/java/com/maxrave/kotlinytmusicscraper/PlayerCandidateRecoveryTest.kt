package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.BoundedMemoryCache
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.kotlinytmusicscraper.utils.PreflightKey
import com.maxrave.kotlinytmusicscraper.utils.rememberVerifiedAudio
import com.maxrave.kotlinytmusicscraper.utils.PlayerCandidate
import com.maxrave.kotlinytmusicscraper.utils.pickPlayerCandidate
import com.maxrave.kotlinytmusicscraper.utils.audioProbeOffset
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PlayerCandidateRecoveryTest {
    @Test fun onlySeekableLongEmbeddedAudioChecksBeyondThePreview() {
        val base = "https://media.googlevideo.com/videoplayback?mime=audio%2Fmp4"
        val long = "$base&clen=2162688"
        assertEquals(2_097_152L, long.toHttpUrl().audioProbeOffset(true))
        assertEquals(2_097_152L, long.replace("mp4", "webm").toHttpUrl().audioProbeOffset(true))
        assertEquals(0L, long.toHttpUrl().audioProbeOffset(false))
        for (url in listOf(base, "$base&clen=0", "$base&clen=131071", "$base&clen=invalid",
            "$long&range=0-100", "$long&live=1", "$long&clen=22", long.replace("audio", "video"),
            long.replace(".googlevideo.com", ".googlevideo.com.invalid"), long.replace("https", "http"))
        ) assertEquals(0L, url.toHttpUrl().audioProbeOffset(true))
    }

    @Test fun smallerAudioFilesUseTheirLastDisjointBlockAndLargeFilesStopAtTwoMiB() {
        fun offset(length: Long) =
            "https://a.googlevideo.com/videoplayback?mime=audio%2Fwebm&clen=$length".toHttpUrl().audioProbeOffset(true)
        assertEquals(0L, offset(Long.MIN_VALUE))
        assertEquals(65_536L, offset(131_072))
        assertEquals(1_769_432L, offset(1_834_968))
        assertEquals(2_031_616L, offset(2_097_152))
        assertEquals(2_097_151L, offset(2_162_687))
        assertEquals(2_097_152L, offset(Long.MAX_VALUE))
    }

    @Test fun fullRangeOnlyCoversTheExactCandidateRouteAndSession() {
        val id = UUID.randomUUID().toString()
        val cache = BoundedMemoryCache<PreflightKey, Pair<Long, Boolean>>(8)
        val aac = PlayerCandidate(140, url(id, "aac"))
        val opus = PlayerCandidate(251, url(id, "opus"))
        val key = PreflightKey(aac.url, "bt", 3)
        assertFalse(cache.rememberVerifiedAudio(id, key, aac, listOf(opus), 15))
        assertFalse(cache.rememberVerifiedAudio(id, key, opus, listOf(opus), 15))
        assertTrue(cache.rememberVerifiedAudio(id, key, aac, listOf(opus, aac), 15))
        assertEquals(8015L to true, cache[key])
        assertNull(cache[key.copy(route = "wifi")])
        assertNull(cache[key.copy(session = 4)])
        assertNull(cache[key.copy(url = opus.url)])
    }

    @Test fun aFullRangeCannotOverrideARecentFailureOrClientPenalty() {
        val id = UUID.randomUUID().toString()
        val cache = BoundedMemoryCache<PreflightKey, Pair<Long, Boolean>>(8)
        val aac = PlayerCandidate(140, url(id, "aac"))
        val key = PreflightKey(aac.url, "bt", 1)
        cache[key] = 50L to false
        assertFalse(cache.rememberVerifiedAudio(id, key, aac, listOf(aac), 35))
        assertEquals(50L to false, cache[key])
        StreamHealthRegistry.markMediaItagFailure(id, 140)
        assertFalse(cache.rememberVerifiedAudio(id, key, aac, listOf(aac), 51))
        StreamHealthRegistry.beginRetry(id)
        StreamHealthRegistry.markPlaybackRejection(aac.url, id, 140)
        val fresh = PlayerCandidate(140, url(id, "other"))
        assertFalse(cache.rememberVerifiedAudio(id, key.copy(url = fresh.url), fresh, listOf(fresh), 52))
        StreamHealthRegistry.beginRetry(id)
        assertFalse(cache.rememberVerifiedAudio(id, key, aac, listOf(aac), 54))
        assertTrue(StreamHealthRegistry.isUrlBlocked(aac.url))
    }

    @Test fun selectionCannotEraseARejectionRecordedDuringItsProbe() {
        val id = UUID.randomUUID().toString()
        val candidate = PlayerCandidate(140, url(id, "late-probe"))
        assertNull(pickPlayerCandidate(id, listOf(candidate), 1) {
            StreamHealthRegistry.markPlaybackRejection(candidate.url, id, candidate.itag)
            true
        })
        assertTrue(StreamHealthRegistry.isUrlBlocked(candidate.url))
        assertTrue(StreamHealthRegistry.shouldTryClientLater(id, candidate.url))
    }
    @Test fun stoppingAnExpiredProbeBudgetDoesNotPoisonAnUntestedUrl() {
        val id = java.util.UUID.randomUUID().toString()
        val candidate = PlayerCandidate(251, "https://fixture.googlevideo.com/videoplayback?c=VISIONOS&id=$id")
        assertNull(pickPlayerCandidate(id, listOf(candidate), 2, canProbe = { false }) { error("No request should start") })
        assertFalse(StreamHealthRegistry.isUrlBlocked(candidate.url))
        assertNotNull(pickPlayerCandidate(id, listOf(candidate), 1) { true })
    }
    private fun url(id: String, variant: String) = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id&variant=$variant"

    @Test fun oneRejectedFormatDoesNotHideAWorkingFormatFromTheSameClient() {
        val id = UUID.randomUUID().toString()
        val bad = PlayerCandidate(251, url(id, "bad"))
        val good = PlayerCandidate(140, url(id, "good"))
        val tried = mutableListOf<String>()
        val result = pickPlayerCandidate(id, listOf(bad, good), 2) { candidate ->
            tried += candidate.url
            if (candidate == good) { StreamHealthRegistry.markCandidateValidated(candidate.url); true } else false
        }
        assertEquals(good, result)
        assertEquals(listOf(bad.url, good.url), tried)
        assertTrue(StreamHealthRegistry.isUrlBlocked(bad.url))
        assertFalse(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
    }

    @Test fun anUnexpiredClientPenaltyCannotSuppressANewlyIssuedWorkingLink() {
        val id = UUID.randomUUID().toString()
        StreamHealthRegistry.markClientFailure(id, "VISIONOS")
        val fresh = PlayerCandidate(251, url(id, "fresh"))
        assertEquals(fresh, pickPlayerCandidate(id, listOf(fresh), 1) { true })
    }

    @Test fun skippedBadUrlsDoNotConsumeTheNetworkProbeBudget() {
        val id = UUID.randomUUID().toString()
        StreamHealthRegistry.markClientFailure(id, "VISIONOS")
        val bad = (1..8).map { PlayerCandidate(251, url(id, "bad$it").replace("c=VISIONOS", "c=WEB")) }
        bad.forEach { StreamHealthRegistry.markUrlFailure(it.url) }
        val good = PlayerCandidate(140, url(id, "good"))
        var probes = 0
        assertEquals(good, pickPlayerCandidate(id, bad + good, 1) { probes++; true })
        assertEquals(1, probes)
    }

    @Test fun anExhaustedBudgetNeverPromotesARejectedOrUncheckedLink() {
        val id = UUID.randomUUID().toString()
        var probes = 0
        assertNull(pickPlayerCandidate(id, (1..9).map { PlayerCandidate(it, url(id, "$it")) }, 2) { probes++; false })
        assertEquals(2, probes)
    }
}
