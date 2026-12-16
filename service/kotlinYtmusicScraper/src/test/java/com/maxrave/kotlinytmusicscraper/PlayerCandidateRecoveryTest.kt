package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.StreamHealthRegistry
import com.maxrave.kotlinytmusicscraper.utils.PlayerCandidate
import com.maxrave.kotlinytmusicscraper.utils.pickPlayerCandidate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PlayerCandidateRecoveryTest {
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
