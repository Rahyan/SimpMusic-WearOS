package com.maxrave.common

import org.junit.Assert.*
import org.junit.Test

class OfflinePlaylistPlanTest {
    private fun track(id: String) = OfflineTrackEstimate(id, "Track $id", 60)
    private val size = 60L * 32_000

    @Test fun sharedTracksDownloadOnce() {
        val plan = planOfflinePlaylists(listOf(track("a"), track("b"), track("a")), emptyMap(), emptySet(),
            emptySet(), emptySet(), emptyMap(), size * 2, true)
        assertEquals(listOf("a", "b"), plan.downloadIds)
        assertEquals(setOf("a", "b"), plan.ownedEstimates.keys)
        assertFalse(plan.budgetBlocked)
    }

    @Test fun manualDownloadsAreNeverClaimedOrRemoved() {
        val plan = planOfflinePlaylists(listOf(track("manual")), mapOf("stale" to size), setOf("manual", "stale"),
            setOf("manual"), emptySet(), emptyMap(), size * 2, true)
        assertEquals(setOf("stale"), plan.removeIds)
        assertFalse("manual" in plan.ownedEstimates)
        assertTrue(plan.downloadIds.isEmpty())
    }

    @Test fun pinnedAndQueuedTracksSurviveCleanup() {
        val plan = planOfflinePlaylists(listOf(track("shared")), mapOf("shared" to size, "queue" to size, "old" to size),
            setOf("shared", "queue", "old"), setOf("shared"), setOf("queue"), emptyMap(), size * 3, true)
        assertEquals(setOf("old"), plan.removeIds)
        assertEquals(setOf("shared", "queue"), plan.ownedEstimates.keys)
    }

    @Test fun cleanupRequiresOptIn() {
        val plan = planOfflinePlaylists(emptyList(), mapOf("old" to size), setOf("old"), setOf("old"),
            emptySet(), emptyMap(), size * 2, false)
        assertTrue(plan.removeIds.isEmpty())
        assertEquals(setOf("old"), plan.ownedEstimates.keys)
    }

    @Test fun budgetStopsNewFilesWithoutEvictingReadyMusic() {
        val plan = planOfflinePlaylists(listOf(track("ready"), track("new")), mapOf("ready" to size), setOf("ready"),
            setOf("ready"), emptySet(), mapOf("ready" to size), size, true)
        assertTrue(plan.budgetBlocked)
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.removeIds.isEmpty())
    }

    @Test fun largerActualFileAndPendingReservationsUseBudget() {
        val plan = planOfflinePlaylists(listOf(track("ready"), track("new")), mapOf("ready" to size), setOf("ready"),
            setOf("ready"), emptySet(), mapOf("ready" to size * 3), size * 2, true)
        assertTrue(plan.budgetBlocked)
        assertEquals(setOf("ready"), plan.ownedEstimates.keys)
    }

    @Test fun loweringBudgetAlsoStopsRetriesOfOwnedFiles() {
        val plan = planOfflinePlaylists(listOf(track("failed")), mapOf("failed" to size * 2), setOf("failed"),
            emptySet(), emptySet(), emptyMap(), size, true)
        assertTrue(plan.budgetBlocked)
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.removeIds.isEmpty())
    }

    @Test fun loweringBudgetRetainsQueuedRequestsAndBlocksNewOnes() {
        val plan = planOfflinePlaylists(
            required = listOf(track("queued"), track("new")),
            owned = mapOf("queued" to size),
            existing = setOf("queued"),
            busyOrReady = setOf("queued"),
            protected = emptySet(),
            reservedBytes = mapOf("queued" to size),
            budgetBytes = size - 1,
            removeStale = true,
        )
        assertEquals(emptyList<String>(), plan.downloadIds)
        assertEquals(emptySet<String>(), plan.removeIds)
        assertEquals(mapOf("queued" to size), plan.ownedEstimates)
        assertTrue(plan.budgetBlocked)
    }

    @Test fun protectedStaleTrackStillConsumesBudget() {
        val plan = planOfflinePlaylists(
            required = listOf(track("new")),
            owned = mapOf("protected" to size),
            existing = setOf("protected"),
            busyOrReady = setOf("protected"),
            protected = setOf("protected"),
            reservedBytes = mapOf("protected" to size * 2),
            budgetBytes = size * 2,
            removeStale = true,
        )
        assertEquals(emptyList<String>(), plan.downloadIds)
        assertEquals(emptySet<String>(), plan.removeIds)
        assertEquals(mapOf("protected" to size), plan.ownedEstimates)
        assertTrue(plan.budgetBlocked)
    }

    @Test fun savedReservationWithoutAnIndexedRequestCanBeRetriedAtTheBudgetLimit() {
        // The reservation is written before dispatch, so the downloader may not know about it yet.
        val plan = planOfflinePlaylists(
            required = listOf(track("reserved"), track("new")),
            owned = mapOf("reserved" to size),
            existing = emptySet(),
            busyOrReady = emptySet(),
            protected = emptySet(),
            reservedBytes = mapOf("reserved" to size),
            budgetBytes = size,
            removeStale = false,
        )
        assertEquals(listOf("reserved"), plan.downloadIds)
        assertEquals(emptySet<String>(), plan.removeIds)
        assertEquals(mapOf("reserved" to size), plan.ownedEstimates)
        assertTrue(plan.budgetBlocked)
    }

    @Test fun retryingManualFileDoesNotTransferOwnership() {
        val plan = planOfflinePlaylists(listOf(track("manual")), emptyMap(), setOf("manual"), emptySet(),
            emptySet(), emptyMap(), size, true)
        assertEquals(listOf("manual"), plan.downloadIds)
        assertTrue(plan.ownedEstimates.isEmpty())
    }
    @Test fun loweringBudgetRetainsQueuedRequestsAndBlocksNewOnes() {
        val plan = planOfflinePlaylists(
            required = listOf(track("queued"), track("new")),
            owned = mapOf("queued" to size),
            existing = setOf("queued"),
            busyOrReady = setOf("queued"),
            protected = emptySet(),
            reservedBytes = mapOf("queued" to size),
            budgetBytes = size - 1,
            removeStale = true,
        )
        assertEquals(emptyList<String>(), plan.downloadIds)
        assertEquals(emptySet<String>(), plan.removeIds)
        assertEquals(mapOf("queued" to size), plan.ownedEstimates)
        assertTrue(plan.budgetBlocked)
    }

    @Test fun protectedStaleTrackStillConsumesBudget() {
        val plan = planOfflinePlaylists(
            required = listOf(track("new")),
            owned = mapOf("protected" to size),
            existing = setOf("protected"),
            busyOrReady = setOf("protected"),
            protected = setOf("protected"),
            reservedBytes = mapOf("protected" to size * 2),
            budgetBytes = size * 2,
            removeStale = true,
        )
        assertEquals(emptyList<String>(), plan.downloadIds)
        assertEquals(emptySet<String>(), plan.removeIds)
        assertEquals(mapOf("protected" to size), plan.ownedEstimates)
        assertTrue(plan.budgetBlocked)
    }

    @Test fun savedReservationWithoutAnIndexedRequestCanBeRetriedAtTheBudgetLimit() {
        // The reservation is written before dispatch, so the downloader may not know about it yet.
        val plan = planOfflinePlaylists(
            required = listOf(track("reserved"), track("new")),
            owned = mapOf("reserved" to size),
            existing = emptySet(),
            busyOrReady = emptySet(),
            protected = emptySet(),
            reservedBytes = mapOf("reserved" to size),
            budgetBytes = size,
            removeStale = false,
        )
        assertEquals(listOf("reserved"), plan.downloadIds)
        assertEquals(emptySet<String>(), plan.removeIds)
        assertEquals(mapOf("reserved" to size), plan.ownedEstimates)
        assertTrue(plan.budgetBlocked)
    }


    @Test fun batchesReserveOnlyTheRequestsTheyActuallyDispatch() {
        val plan = planOfflinePlaylists((1..500).map { track("$it") }, emptyMap(), emptySet(), emptySet(),
            emptySet(), emptyMap(), Long.MAX_VALUE, false, maxDownloads = 20)
        assertEquals(20, plan.downloadIds.size)
        assertEquals(20, plan.ownedEstimates.size)
        assertTrue(plan.batchPending)
        assertFalse(plan.budgetBlocked)
    }
    @Test fun storageIncludesOtherTransfersAndStopsBeforeTheReserveIsConsumed() {
        val plan = planOfflinePlaylists(listOf(track("new")), emptyMap(), emptySet(), emptySet(),
            emptySet(), emptyMap(), Long.MAX_VALUE, false, storageBytes = size * 2 - 1,
            storageReservations = mapOf("other" to size))
        assertTrue(plan.storageBlocked)
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.ownedEstimates.isEmpty())
    }
    @Test fun replayedUnindexedReservationDoesNotReserveDiskSpaceTwice() {
        val plan = planOfflinePlaylists(listOf(track("reserved"), track("new")), mapOf("reserved" to size), emptySet(), emptySet(),
            emptySet(), emptyMap(), size * 2, false, storageBytes = size,
            storageReservations = mapOf("reserved" to size))
        assertEquals(listOf("reserved"), plan.downloadIds)
        assertTrue(plan.storageBlocked)
    }
    @Test fun partialFileReservesOnlyItsRemainingBytes() {
        val plan = planOfflinePlaylists(listOf(track("partial")), mapOf("partial" to size), setOf("partial"), emptySet(),
            emptySet(), emptyMap(), size, false, storageBytes = size / 2,
            storageReservations = mapOf("partial" to size / 2), remainingBytes = mapOf("partial" to size / 2))
        assertEquals(listOf("partial"), plan.downloadIds)
        assertFalse(plan.storageBlocked)
    }
    @Test fun reducedFreeSpaceBlocksEvenPreviouslyReservedRequests() {
        val plan = planOfflinePlaylists(listOf(track("reserved")), mapOf("reserved" to size), emptySet(), emptySet(),
            emptySet(), emptyMap(), size, false, storageBytes = size - 1,
            storageReservations = mapOf("reserved" to size))
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.storageBlocked)
    }
    @Test fun fullOutstandingBatchDefersUnindexedSongsWithoutReservingThem() {
        val plan = planOfflinePlaylists(listOf(track("new")), emptyMap(), emptySet(), emptySet(),
            emptySet(), emptyMap(), size, false, maxDownloads = 0)
        assertTrue(plan.batchPending)
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.ownedEstimates.isEmpty())
    }

    @Test fun aBlockedReplayCannotSpendItsOccupiedSlotOnAnotherExistingFile() {
        val plan = planOfflinePlaylists(listOf(track("pending"), track("manual-failed")), mapOf("pending" to size * 2),
            setOf("manual-failed"), emptySet(), emptySet(), emptyMap(), size, false,
            maxDownloads = 1, pendingRequests = setOf("pending"), maxNewDownloads = 0)
        assertTrue(plan.downloadIds.isEmpty())
        assertTrue(plan.budgetBlocked)
        assertTrue(plan.batchPending)
        assertEquals(mapOf("pending" to size * 2), plan.ownedEstimates)
    }

}
