package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.StreamHealthRegistry
import com.maxrave.kotlinytmusicscraper.utils.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PlayerCandidateRecoveryStagesTest {
    @Test fun coldPublicDecoderGetsItsBoundedStageWithoutAnUnlimitedRetry() {
        var clock = 0L
        val recovery = PlayerCandidateRecovery<String>(nowMs = { clock })
        assertFalse(recovery.accept("native", listOf(candidate("VISIONOS", "fresh")), { true }) { true })
        recovery.allowSlowAlternative(StandaloneWebPlayer.TIMEOUT_MS)
        clock = StandaloneWebPlayer.TIMEOUT_MS - 1_200
        assertTrue(recovery.canProbe())
        assertEquals(1_200L, recovery.alternativeTimeRemaining(StandaloneWebPlayer.TIMEOUT_MS))
        clock = StandaloneWebPlayer.TIMEOUT_MS + 1
        assertFalse(recovery.canProbe())
        assertThrows(IllegalArgumentException::class.java) { recovery.allowSlowAlternative(StandaloneWebPlayer.TIMEOUT_MS + 1) }
    }
    @Test fun aBoundedTokenAlternativeCanCompleteAfterTheDirectClientBudget() {
        var clock = 0L
        val recovery = PlayerCandidateRecovery<String>(nowMs = { clock })
        assertFalse(recovery.accept("native", listOf(candidate("VISIONOS", "fresh")), { true }) { true })
        clock = 1_000
        recovery.allowSlowAlternative(32_000)
        clock = 20_000
        assertTrue(recovery.canProbe())
        assertEquals(13_000L, recovery.alternativeTimeRemaining(32_000))
        assertTrue(recovery.accept("token", listOf(candidate("WEB_REMIX", "fresh")), { false }) { true })
        clock = 33_001
        assertFalse(recovery.canProbe())
    }
    private val id = UUID.randomUUID().toString()
    private fun candidate(client: String, suffix: String) = PlayerCandidate(251, "https://fixture.googlevideo.com/videoplayback?c=$client&id=$id&$suffix")
    private fun rejectRuntime(client: String) = candidate(client, "old").also {
        StreamHealthRegistry.markPlaybackRejection(it.url, id, it.itag)
    }
    private fun choose(candidates: List<PlayerCandidate>, probe: (PlayerCandidate) -> Boolean) =
        pickPlayerCandidate(id, candidates, 2, probe = probe) != null

    @Test fun anotherProviderGetsATurnBeforeAFreshLinkFromTheFailedRuntimeClient() {
        val old = rejectRuntime("VISIONOS")
        val fresh = candidate("VISIONOS", "fresh")
        val other = candidate("ANDROID", "other")
        val probes = mutableListOf<PlayerCandidate>()
        val recovery = PlayerCandidateRecovery<String>()
        fun accept(name: String, candidate: PlayerCandidate) = recovery.accept(name, listOf(candidate),
            { StreamHealthRegistry.shouldTryClientLater(id, it.url) }) { values -> choose(values) { probes += it; true } }
        assertFalse(accept("newpipe", fresh))
        assertTrue(probes.isEmpty())
        assertTrue(accept("direct", other))
        assertEquals(listOf(other), probes)
        assertTrue(StreamHealthRegistry.isUrlBlocked(old.url))
    }

    @Test fun theOnlyFreshReplacementIsStillAvailableAfterOtherProvidersFail() {
        val old = rejectRuntime("VISIONOS")
        val fresh = candidate("VISIONOS", "fresh")
        val probes = mutableListOf<PlayerCandidate>()
        val recovery = PlayerCandidateRecovery<String>()
        assertFalse(recovery.accept("fresh", listOf(old, fresh), { StreamHealthRegistry.shouldTryClientLater(id, it.url) }) {
            values -> choose(values) { probes += it; true }
        })
        assertEquals("fresh", recovery.recover())
        assertEquals(listOf(fresh), probes)
    }

    @Test fun aFailedDeferredProbeCannotPromoteTheResponse() {
        rejectRuntime("VISIONOS")
        val recovery = PlayerCandidateRecovery<String>()
        assertFalse(recovery.accept("bad", listOf(candidate("VISIONOS", "fresh")), { true }) { values -> choose(values) { false } })
        assertNull(recovery.recover())
    }

    @Test fun aPreflightOnlyFailureDoesNotDelayAValidReplacement() {
        val old = candidate("VISIONOS", "old")
        StreamHealthRegistry.rememberCandidate(id, old.itag, old.url)
        StreamHealthRegistry.markUrlFailure(old.url)
        val recovery = PlayerCandidateRecovery<String>()
        assertTrue(recovery.accept("fresh", listOf(candidate("VISIONOS", "fresh")), { StreamHealthRegistry.shouldTryClientLater(id, it.url) }) {
            values -> choose(values) { true }
        })
    }

    @Test fun deferredProbesStillPropagateCancellation() {
        val recovery = PlayerCandidateRecovery<String>()
        recovery.accept("cancelled", listOf(candidate("VISIONOS", "fresh")), { true }) { throw CancellationException("Leaving playback") }
        assertThrows(CancellationException::class.java) { recovery.recover() }
    }

    @Test fun slowAlternativesCannotStarveTheAvailableFreshReplacement() {
        var clock = 0L
        val recovery = PlayerCandidateRecovery<String>(alternativeBudgetMs = 8_000, nowMs = { clock })
        val fresh = candidate("VISIONOS", "fresh")
        var probes = 0
        assertFalse(recovery.accept("fresh", listOf(fresh), { true }) {
            assertTrue(recovery.canProbe()); probes++; true
        })
        clock = 8_001
        assertEquals(0L, recovery.alternativeTimeRemaining(30_000))
        assertFalse(recovery.accept("too late", listOf(candidate("ANDROID", "later")), { false }) { error("Budget already elapsed") })
        assertEquals("fresh", recovery.recover())
        assertEquals(1, probes)
    }
}
