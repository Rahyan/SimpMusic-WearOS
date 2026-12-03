package com.maxrave.common

import org.junit.Assert.*
import org.junit.Test

class WatchStorageUsageTest {
    @Test fun separatesCompletedMusicPartialDownloadsAndTheRestOfTheWatch() {
        val usage = WatchStorageUsage.from(1000, 200, 150, 100)
        assertEquals(100L, usage.savedMusicBytes)
        assertEquals(50L, usage.otherDownloadBytes)
        assertEquals(650L, usage.otherBytes)
        assertEquals(1000L, usage.freeBytes + usage.downloadBytes + usage.otherBytes)
    }

    @Test fun olderWatchRepliesKeepTheCompletedMusicSizeUnknown() {
        val usage = WatchStorageUsage.from(1000, 200, 150, null)
        assertNull(usage.savedMusicBytes)
        assertNull(usage.otherDownloadBytes)
        assertEquals(150L, usage.downloadBytes)
    }

    @Test fun clampsNonAtomicCacheAndFilesystemSnapshotsWithoutNegativeCategories() {
        val usage = WatchStorageUsage.from(1000, 900, 200, 300)
        assertEquals(100L, usage.downloadBytes)
        assertEquals(100L, usage.savedMusicBytes)
        assertEquals(0L, usage.otherDownloadBytes)
        assertEquals(0L, usage.otherBytes)
    }

    @Test fun missingCapacityAndInvalidCountersNeverProduceAnInvalidFraction() {
        val usage = WatchStorageUsage.from(-1, -200, -150, -100)
        assertEquals(0L, usage.totalBytes)
        assertEquals(0L, usage.freeBytes)
        assertEquals(0L, usage.downloadBytes)
        assertEquals(0L, usage.otherBytes)
    }
}
