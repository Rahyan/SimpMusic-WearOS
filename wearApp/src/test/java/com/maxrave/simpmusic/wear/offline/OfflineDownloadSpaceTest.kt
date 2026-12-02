package com.maxrave.simpmusic.wear.offline

import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.common.OfflinePlaylistPlan
import org.junit.Assert.*
import org.junit.Test

class OfflineDownloadSpaceTest {
    private fun file(state: Int, bytes: Long, length: Long) = DownloadHandler.AudioDownload(state, bytes, length)
    @Test fun remainingTransfersAndUnindexedCommandsReserveSpaceOnce() {
        val inventory = mapOf("running" to file(DownloadHandler.STATE_DOWNLOADING, 400, 1000))
        val result = offlineDownloadSpace(inventory, emptySet(), mapOf("running" to 1000), mapOf("running" to 1000, "pending" to 2000))
        assertEquals(mapOf("running" to 600L, "pending" to 2000L), result.reservations)
    }
    @Test fun terminalFailuresDoNotReserveDiskUntilExplicitlyRetried() {
        val result = offlineDownloadSpace(mapOf("failed" to file(DownloadHandler.STATE_FAILED, 100, 500)), emptySet(), mapOf("failed" to 500), emptyMap())
        assertTrue(result.reservations.isEmpty())
        assertEquals(400L, result.remaining["failed"])
    }
    @Test fun completeIndexWithoutVerifiedCacheNeedsAWholeFileAgain() {
        val result = offlineDownloadSpace(mapOf("lost" to file(DownloadHandler.STATE_COMPLETED, 500, 500)), emptySet(), mapOf("lost" to 500), emptyMap())
        assertEquals(500L, result.remaining["lost"])
    }
    @Test fun sharedReservationsUseTheLargerEstimateWithoutDoubleCounting() {
        assertEquals(mapOf("shared" to 200L), mergeOfflineReservations(mapOf("shared" to 200L), mapOf("shared" to 100L)))
    }
    @Test fun progressCountsPlaylistOccurrencesWhileDownloadIdentityStaysShared() {
        val inventory = mapOf("a" to file(DownloadHandler.STATE_FAILED, 0, -1), "b" to file(DownloadHandler.STATE_DOWNLOADING, 0, -1))
        assertEquals(OfflineDownloadProgress(2, 1, 0), offlineDownloadProgress(listOf("a", "b", "a"), setOf("a"), inventory))
    }
    @Test fun aQueuedRequestIsWaitingRatherThanActivelyTransferring() {
        assertEquals(OfflineDownloadProgress(waiting = 1), offlineDownloadProgress(listOf("a"), emptySet(),
            mapOf("a" to file(DownloadHandler.STATE_QUEUED, 0, -1))))
    }
    @Test fun aStaticBudgetDoesNotWaitForAnUnrelatedManualTransfer() {
        val plan = OfflinePlaylistPlan(emptyList(), emptySet(), mapOf("owned" to 100L), budgetBlocked = true)
        assertFalse(plan.waitsForReservations(mapOf("manual" to file(DownloadHandler.STATE_DOWNLOADING, 0, 100))))
    }
    @Test fun diskHeadroomCanImproveWhenAnUnrelatedTransferFinishes() {
        val plan = OfflinePlaylistPlan(emptyList(), emptySet(), emptyMap(), budgetBlocked = false, storageBlocked = true)
        assertTrue(plan.waitsForReservations(mapOf("manual" to file(DownloadHandler.STATE_DOWNLOADING, 0, 100))))
    }
    @Test fun aFinalBudgetFailureStopsOnceItsOwnedFilesAreComplete() {
        val plan = OfflinePlaylistPlan(emptyList(), emptySet(), mapOf("owned" to 100L), budgetBlocked = true)
        assertFalse(plan.waitsForReservations(mapOf("owned" to file(DownloadHandler.STATE_COMPLETED, 100, 100))))
    }
    @Test fun aNewBatchNeedsToSettleEvenBeforeItsCommandsHaveBeenIndexed() {
        val plan = OfflinePlaylistPlan(listOf("new"), emptySet(), mapOf("new" to 100L), budgetBlocked = true)
        assertTrue(plan.waitsForReservations(emptyMap()))
    }
}
