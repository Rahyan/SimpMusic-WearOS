package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.SharedPlaybackRequests
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SharedPlaybackRequestsTest {
    @Test fun simultaneousConsumersShareOneLookupAndOneCanCancel() = runBlocking {
        val shared = SharedPlaybackRequests<String, String>()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var calls = 0
        val first = async { shared.run("guest") { calls++; entered.complete(Unit); release.await(); "stream" } }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { shared.run("guest") { error("Duplicate lookup") } }
        first.cancelAndJoin()
        assertTrue(second.isActive)
        release.complete(Unit)
        assertEquals("stream", second.await()); assertEquals(1, calls)
        assertEquals("fresh", shared.run("guest") { "fresh" }) // No completed URL cache.
    }

    @Test fun losingTheLastConsumerCancelsNetworkWorkAndAllowsANewLookup() = runBlocking {
        val shared = SharedPlaybackRequests<String, String>()
        val entered = CompletableDeferred<Unit>(); val cancelled = CompletableDeferred<Unit>()
        val request = launch { shared.run("guest") {
            try { entered.complete(Unit); awaitCancellation() }
            finally { cancelled.complete(Unit) }
        } }
        entered.await(); request.cancelAndJoin()
        withTimeout(2_000) { cancelled.await() }
        assertEquals("new", shared.run("guest") { "new" })
    }

    @Test fun contextKeysStaySeparateAndPendingWorkIsBounded() = runBlocking {
        val shared = SharedPlaybackRequests<String, String>(1)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val first = async { shared.run("old-context") { entered.complete(Unit); release.await(); "old" } }
        entered.await()
        try { shared.run("new-context") { "must not start" }; fail("Expected capacity limit") }
        catch (_: java.io.IOException) { }
        release.complete(Unit); assertEquals("old", first.await())
        assertEquals("new", shared.run("new-context") { "new" })
    }

    @Test fun failedLookupDoesNotPoisonTheNextAttempt() = runBlocking {
        val shared = SharedPlaybackRequests<String, String>()
        try { shared.run("guest") { throw java.io.IOException("refused") }; fail("Expected failure") }
        catch (_: java.io.IOException) { }
        assertEquals("recovered", shared.run("guest") { "recovered" })
    }
}
