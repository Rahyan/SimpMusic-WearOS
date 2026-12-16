package com.maxrave.kotlinytmusicscraper.utils

import kotlinx.coroutines.CancellationException

/** Try other clients before recently failed playback clients, without extracting every provider twice. */
internal class PlayerCandidateRecovery<T : Any>(
    private val alternativeBudgetMs: Long = 8_000,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val deferred = mutableListOf<Pair<T, () -> Boolean>>()
    private var firstDeferredAt: Long? = null
    private var recovering = false
    private var currentBudgetMs = alternativeBudgetMs

    /** A lazy attestation/decoder is slower than a direct request. Its caller still owns the
     * whole lookup deadline, so extending this stage cannot create an unbounded retry loop. */
    @Synchronized fun allowSlowAlternative(budgetMs: Long) {
        require(budgetMs in 1..StandaloneWebPlayer.TIMEOUT_MS)
        if (firstDeferredAt != null) { firstDeferredAt = nowMs(); currentBudgetMs = budgetMs }
    }

    @Synchronized fun alternativeTimeRemaining(maximumMs: Long): Long = firstDeferredAt?.let {
        minOf(maximumMs, (currentBudgetMs - (nowMs() - it)).coerceAtLeast(0))
    } ?: maximumMs

    @Synchronized fun canProbe(): Boolean = recovering || alternativeTimeRemaining(1) > 0

    @Synchronized fun accept(value: T, candidates: List<PlayerCandidate>, defer: (PlayerCandidate) -> Boolean,
        choose: (List<PlayerCandidate>) -> Boolean): Boolean {
        val (later, immediate) = candidates.partition(defer)
        if (later.isNotEmpty() && firstDeferredAt == null) firstDeferredAt = nowMs()
        if (immediate.isNotEmpty() && canProbe() && choose(immediate)) return true
        if (later.isNotEmpty() && deferred.size < 32) deferred += value to { choose(later) }
        return false
    }

    @Synchronized fun recover(): T? {
        recovering = true
        try {
            for ((value, probe) in deferred) {
                try { if (probe()) return value }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* A failed probe cannot promote an unchecked response. */ }
            }
            return null
        } finally { recovering = false }
    }
}
