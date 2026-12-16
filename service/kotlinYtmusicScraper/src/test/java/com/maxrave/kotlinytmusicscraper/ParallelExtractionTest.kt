package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ParallelExtractionTest {
    @Test fun cancellingOneLookupStopsItsChildWithoutStoppingAnotherLookup(): Unit = runBlocking {
        val workers = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(2)
        val cancelled = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val releaseOther = CountDownLatch(1)
        try {
            val first = launch(Dispatchers.Default) { BlockingExtraction.run(5_000) {
                BlockingExtraction.fork(workers) {
                    val registration = BlockingExtraction.onCancel { cancelled.countDown() }
                    try { started.countDown(); CountDownLatch(1).await() }
                    finally { registration.close(); finished.countDown() }
                }.await()
            } }
            val other = async(Dispatchers.Default) { BlockingExtraction.run(5_000) {
                BlockingExtraction.fork(workers) { started.countDown(); releaseOther.await(); "still available" }.await()
            } }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            first.cancelAndJoin()
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            assertFalse(other.isCompleted)
            releaseOther.countDown()
            assertEquals("still available", other.await())
        } finally { releaseOther.countDown(); workers.shutdownNow() }
    }

    @Test fun childFailuresKeepTheirOriginalFailureCategory(): Unit = runBlocking {
        val worker = Executors.newSingleThreadExecutor()
        try {
            val failure = runCatching { BlockingExtraction.run(2_000) {
                BlockingExtraction.fork<String>(worker) { throw IOException("fixture") }.await()
            } }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals("fixture", failure?.message)
        } finally { worker.shutdownNow() }
    }
}
