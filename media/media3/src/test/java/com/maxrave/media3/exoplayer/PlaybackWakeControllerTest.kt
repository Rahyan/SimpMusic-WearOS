package com.maxrave.media3.exoplayer

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackWakeControllerTest {
    @Test fun verifiedOfflineSourcesReleaseNetworkWakeWithoutBlockingThePlayer() = runBlocking {
        val found = CompletableDeferred<Boolean>()
        val states = mutableListOf<Boolean>()
        val policy = PlaybackWakeController<String>(this, { found.await() }, states::add)
        policy.changed("prepared-track")
        assertEquals(listOf(true), states)
        yield()
        found.complete(true); yield()
        assertEquals(listOf(true, false), states)
    }

    @Test fun aStaleLookupCannotDropTheNextTracksNetworkWake() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val states = mutableListOf<Boolean>()
        val policy = PlaybackWakeController<String>(this, { key ->
            if (key == "old") withContext(NonCancellable) { entered.complete(Unit); finish.await(); true } else false
        }, states::add)
        policy.changed("old"); entered.await()
        policy.changed("new"); yield()
        finish.complete(Unit); yield(); yield()
        assertTrue(states.last())
    }

    @Test fun clearingPlaybackOrChoosingAnImportedFileNeedsNoInventoryLookup() = runBlocking {
        var lookups = 0
        val states = mutableListOf<Boolean>()
        val policy = PlaybackWakeController<String>(this, { lookups++; false }, states::add)
        policy.changed("imported", knownLocal = true)
        policy.changed(null)
        yield()
        assertEquals(0, lookups)
        assertEquals(listOf(false, false), states)
    }

    @Test fun clearingThePlayerDuringAnOfflineCheckCannotReacquireNetworkWake() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val states = mutableListOf<Boolean>()
        val policy = PlaybackWakeController<String>(this, {
            withContext(NonCancellable) { started.complete(Unit); release.await(); false }
        }, states::add)
        policy.changed("old")
        started.await()
        policy.changed(null)
        release.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(true, false), states)
    }

    @Test fun anUnreadableInventoryKeepsStreamingProtected() = runBlocking {
        val states = mutableListOf<Boolean>()
        val policy = PlaybackWakeController<String>(this, { throw java.io.IOException("Unavailable") }, states::add)
        policy.changed("stream"); yield()
        assertTrue(states.last())
    }
}
