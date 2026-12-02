package com.maxrave.simpmusic.wear.offline

import kotlinx.coroutines.delay

/** Refill without WorkManager's growing failure backoff; yield before its execution time limit. */
internal suspend fun refillOfflineBatches(
    elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    wait: suspend (Long) -> Unit = { delay(it) },
    windowMillis: Long = 8 * 60_000L,
    dispatch: suspend () -> Boolean,
): Boolean {
    val started = elapsedMillis()
    while (true) {
        if (dispatch()) return true
        val remaining = windowMillis - (elapsedMillis() - started)
        if (remaining <= 0) return false
        wait(minOf(10_000L, remaining))
    }
}
