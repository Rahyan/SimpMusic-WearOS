package com.maxrave.common

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class OfflinePlannerStressTest {
    @Test fun generatedInventoriesPreserveOwnershipBudgetAndStorageInvariants() {
        val random = Random(271828)
        repeat(5_000) { iteration ->
            val tracks = (0 until random.nextInt(1, 120)).map {
                OfflineTrackEstimate("song-$it", "Song $it", random.nextInt(1, 600))
            }
            val ids = tracks.map { it.id }
            val owned = tracks.filter { random.nextBoolean() }.associate { it.id to estimatedOfflineBytes(it) }
            val existing = ids.filter { random.nextBoolean() }.toSet()
            val busy = existing.filter { random.nextBoolean() }.toSet()
            val protected = owned.keys.filter { random.nextBoolean() }.toSet()
            val required = tracks.filter { random.nextBoolean() }
            val budget = random.nextLong(1, 120_000_000)
            val available = random.nextLong(0, 120_000_000)
            val reservations = existing.filter { it in busy }.associateWith { random.nextLong(0, 10_000_000) }
            val remaining = tracks.associate { it.id to random.nextLong(0, estimatedOfflineBytes(it) + 1) }
            val slots = random.nextInt(0, 21)
            val pending = ids.filter { random.nextBoolean() }.toSet()
            val newSlots = random.nextInt(0, 21)
            val cleanup = random.nextBoolean()
            val plan = planOfflinePlaylists(required, owned, existing, busy, protected, emptyMap(), budget, cleanup,
                storageBytes = available, storageReservations = reservations, remainingBytes = remaining, maxDownloads = slots,
                pendingRequests = pending, maxNewDownloads = newSlots)
            val reason = "generated inventory $iteration"
            assertEquals(reason, plan.downloadIds.size, plan.downloadIds.distinct().size)
            assertTrue(reason, plan.downloadIds.size <= slots)
            assertTrue(reason, plan.downloadIds.count { it !in pending } <= newSlots)
            assertTrue(reason, plan.downloadIds.all { id -> required.any { it.id == id } && id !in busy })
            assertTrue(reason, plan.removeIds.intersect(protected + required.map { it.id }).isEmpty())
            assertTrue(reason, plan.removeIds.all { it in owned })
            assertEquals(reason, (owned.keys - plan.removeIds) + (plan.downloadIds.toSet() - owned.keys - existing), plan.ownedEstimates.keys)
            val initialCharge = owned.filterKeys { it !in plan.removeIds }.values.sum()
            val newCharge = plan.ownedEstimates.filterKeys { it !in owned }.values.sum()
            assertTrue(reason, newCharge == 0L || initialCharge + newCharge <= budget)
            val newDisk = plan.downloadIds.sumOf { id -> (remaining.getValue(id) - (reservations[id] ?: 0)).coerceAtLeast(0) }
            assertTrue(reason, newDisk <= (available - reservations.values.sum()).coerceAtLeast(0))
        }
    }
}
