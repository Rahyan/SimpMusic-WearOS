package com.maxrave.common

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class StreamCandidateRecoveryTest {
    @Test fun verifiedReplacementClearsOnlyItsOwnTrackAndClientPenalty() {
        val id = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val rejected = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id&old=1"
        val replacement = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id&fresh=1"
        StreamHealthRegistry.rememberCandidate(id, 251, rejected)
        StreamHealthRegistry.markPlaybackRejection(rejected, id, 251)
        StreamHealthRegistry.markClientFailure(other, "VISIONOS")
        StreamHealthRegistry.rememberCandidate(id, 251, replacement)

        // The fresh URL is eligible, while recent runtime failure still favors other clients.
        StreamHealthRegistry.markCandidateValidated(replacement)

        assertFalse(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
        assertFalse(StreamHealthRegistry.isMediaItagBlocked(id, 251))
        assertFalse(StreamHealthRegistry.isMediaCoolingDown(id))
        assertTrue(StreamHealthRegistry.isUrlBlocked(rejected))
        assertTrue(StreamHealthRegistry.isClientBlocked(other, "VISIONOS"))
        assertTrue(StreamHealthRegistry.shouldTryClientLater(id, replacement))
        assertFalse(StreamHealthRegistry.shouldTryClientLater(other, replacement))
    }

    @Test fun inconclusiveProbeDoesNotClearWiderPenalties() {
        val id = UUID.randomUUID().toString()
        val url = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id"
        StreamHealthRegistry.rememberCandidate(id, 251, url)
        StreamHealthRegistry.markPlaybackRejection(url, id, 251)
        assertFalse(StreamHealthRegistry.acceptProbeResult(url, validated = false))
        assertTrue(StreamHealthRegistry.isUrlBlocked(url))
        assertTrue(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
        assertTrue(StreamHealthRegistry.isMediaItagBlocked(id, 251))
    }

    @Test fun aLatePositiveProbeCannotClearANewerRuntimeFailure() {
        val id = UUID.randomUUID().toString()
        val url = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id"
        StreamHealthRegistry.rememberCandidate(id, 251, url)
        StreamHealthRegistry.markPlaybackRejection(url, id, 251)
        assertFalse(StreamHealthRegistry.markCandidateValidated(url))
        assertTrue(StreamHealthRegistry.isUrlBlocked(url))
        assertTrue(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
        assertTrue(StreamHealthRegistry.shouldTryClientLater(id, url))
    }

    @Test fun retryClearsTrackPenaltiesWithoutReusingRejectedLinksOrChangingOtherTracks() {
        val id = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val url = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id"
        StreamHealthRegistry.rememberCandidate(id, 251, url)
        StreamHealthRegistry.markPlaybackRejection(url, id, 251)
        StreamHealthRegistry.markClientFailure(other, "VISIONOS")
        StreamHealthRegistry.beginRetry("${MERGING_DATA_TYPE.VIDEO}$id")
        assertTrue(StreamHealthRegistry.retryGeneration(id) > 0)
        assertEquals(0, StreamHealthRegistry.retryGeneration(other).toInt())
        assertEquals(StreamHealthRegistry.retryGeneration(id), StreamHealthRegistry.retryGeneration("${MERGING_DATA_TYPE.VIDEO}$id"))
        assertFalse(StreamHealthRegistry.isClientBlocked(id, "VISIONOS"))
        assertFalse(StreamHealthRegistry.isMediaItagBlocked(id, 251))
        assertFalse(StreamHealthRegistry.shouldTryClientLater(id, url))
        assertTrue(StreamHealthRegistry.isUrlBlocked(url))
        assertTrue(StreamHealthRegistry.isClientBlocked(other, "VISIONOS"))
    }

    @Test fun aPreflightFailureDoesNotDeferEveryFreshLinkFromTheSameClient() {
        val id = UUID.randomUUID().toString()
        val old = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id&old=1"
        val fresh = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id&new=1"
        StreamHealthRegistry.rememberCandidate(id, 251, old)
        StreamHealthRegistry.markUrlFailure(old)
        assertTrue(StreamHealthRegistry.isClientBlockedByUrl(id, fresh))
        assertFalse(StreamHealthRegistry.shouldTryClientLater(id, fresh))
        assertTrue(StreamHealthRegistry.isUrlBlocked(old))
    }

    @Test fun expiredRuntimeUrlsDoNotNeedToDelayFreshLinksFromTheSameClient() {
        val id = UUID.randomUUID().toString()
        val url = "https://test.googlevideo.com/videoplayback?c=VISIONOS&id=$id"
        StreamHealthRegistry.markPlaybackRejection(url, id, 251, 410)
        assertTrue(StreamHealthRegistry.isUrlBlocked(url))
        assertFalse(StreamHealthRegistry.shouldTryClientLater(id, url))
    }
}
