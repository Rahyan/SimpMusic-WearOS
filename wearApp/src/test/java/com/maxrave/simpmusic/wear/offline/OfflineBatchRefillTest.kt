package com.maxrave.simpmusic.wear.offline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OfflineBatchRefillTest {
    @Test fun batchesRefillAtAFixedIntervalWithoutGrowingFailureBackoff() = runBlocking {
        var clock = 0L
        var batches = 0
        val waits = mutableListOf<Long>()
        assertTrue(refillOfflineBatches(elapsedMillis = { clock }, wait = { waits += it; clock += it }, windowMillis = 600_000) {
            ++batches == 51
        })
        assertEquals(List(50) { 10_000L }, waits)
    }

    @Test fun unfinishedWorkYieldsBeforeTheWorkerTimeLimit() = runBlocking {
        var clock = 0L
        assertFalse(refillOfflineBatches(elapsedMillis = { clock }, wait = { clock += it }, windowMillis = 25_000) { false })
        assertEquals(25_000L, clock)
    }

    @Test fun completedOrPausedWorkDoesNotWait() = runBlocking {
        assertTrue(refillOfflineBatches(wait = { fail("No pending work must not keep a worker alive") }) { true })
    }

    @Test fun cancellationDoesNotCreateAnotherBatch() = runBlocking {
        var batches = 0
        try {
            refillOfflineBatches(wait = { throw CancellationException() }) { batches++; false }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { assertEquals(1, batches) }
    }
}
