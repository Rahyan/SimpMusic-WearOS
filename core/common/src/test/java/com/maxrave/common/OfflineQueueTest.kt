package com.maxrave.common

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OfflineQueueTest {
    @Test fun rejectsEmptyIncompleteAndImplausibleQueues() {
        assertThrows(IllegalArgumentException::class.java) { validateOfflineQueue(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { validateOfflineQueue(listOf(OfflineTrackEstimate("", "Song", 60))) }
        assertThrows(IllegalArgumentException::class.java) { validateOfflineQueue(listOf(OfflineTrackEstimate("long", "Long recording", Int.MAX_VALUE))) }
    }
    @Test fun largeQueuesAndEstimatesOver512MbRemainValid() {
        val tracks = List(1001) { OfflineTrackEstimate("$it", "Song", null) }
        assertEquals(1001L * 300 * 32_000, validateOfflineQueue(tracks))
        assertEquals(tracks, offlineSelection(tracks, 0))
        assertEquals(tracks.take(100), offlineSelection(tracks, 100))
        assertThrows(IllegalArgumentException::class.java) { offlineSelection(tracks, -1) }
    }
    @Test fun duplicateQueueEntriesDownloadOnceAndMissingDurationsHaveAnEstimate() {
        val track = OfflineTrackEstimate("song", "Song", null)
        assertEquals(9_600_000L, validateOfflineQueue(listOf(track, track)))
        assertEquals(1_920_000L, validateOfflineQueue(listOf(track.copy(durationSeconds = 60))))
    }
    @Test fun oldSnapshotsRemainCompatibleAndMalformedOfflineCountsAreBounded() {
        val payload = JSONObject().put("playback", JSONObject().put("generatedAt", 1))
        assertNull(decodeWatchPlayback(payload)!!.offlinePack)
        payload.put("offlinePack", JSONObject().put("total", 1000).put("ready", 2000).put("readySeconds", -5))
        val pack = decodeWatchPlayback(payload)!!.offlinePack!!
        assertEquals(1000, pack.total); assertEquals(1000, pack.ready); assertEquals(0, pack.readySeconds)
    }
    @Test fun largeOfflineProgressAndOptionalLimitsSurviveTheBridge() {
        val payload = JSONObject().put("playback", JSONObject().put("generatedAt", 1)).put("offlinePack",
            JSONObject().put("total", 500).put("sourceTotal", 1001).put("ready", 400).put("active", 20).put("failed", 200)
                .put("trackLimit", 500).put("budgetMb", 0).put("paused", true))
        val pack = decodeWatchPlayback(payload)!!.offlinePack!!
        assertEquals(500, pack.total); assertEquals(1001, pack.sourceTotal)
        assertEquals(20, pack.active); assertEquals(80, pack.failed)
        assertEquals(500, pack.trackLimit); assertEquals(0, pack.budgetMb); assertTrue(pack.paused)
    }
}
