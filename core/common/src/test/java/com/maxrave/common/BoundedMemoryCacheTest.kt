package com.maxrave.common

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class BoundedMemoryCacheTest {
    @Test fun longSessionsStayBoundedAndKeepRecentlyUsedEntries() {
        val cache = BoundedMemoryCache<String, Int>(3)
        cache["active"] = 1
        repeat(10_000) { index -> cache["expired-$index"] = index; cache["active"] }
        assertEquals(3, cache.size)
        assertEquals(1, cache["active"])
        assertNull(cache["expired-0"])
        assertEquals(9999, cache["expired-9999"])
    }

    @Test fun simultaneousRefreshRequestsHaveOneWinner() {
        val cache = BoundedMemoryCache<String, Long>(32)
        val start = CountDownLatch(1)
        val accepted = AtomicInteger()
        val executor = Executors.newFixedThreadPool(8)
        try {
            val tasks = (1..64).map { executor.submit { start.await(); if (cache.replaceIf("track", 1000L) { it == null }) accepted.incrementAndGet() } }
            start.countDown(); tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, accepted.get())
            assertTrue(cache.replaceIf("track", 17_000L) { it == null || 17_000L - it >= 15_000L })
        } finally { executor.shutdownNow() }
    }
}
