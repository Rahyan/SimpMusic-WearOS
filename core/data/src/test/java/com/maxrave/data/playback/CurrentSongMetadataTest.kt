package com.maxrave.data.playback

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test

class CurrentSongMetadataTest {
    private data class Song(val id: String, val explicit: Boolean)
    private data class PolicyRead(val owner: Job, val result: CompletableDeferred<Boolean> = CompletableDeferred())

    @Test fun oldExplicitSongCannotStopItsReplacementAfterASuspendedPreferenceRead() = runBlocking {
        withTimeout(5_000) {
            var current = "old"
            var stopped = 0
            val published = mutableListOf<Song>()
            val entered = CompletableDeferred<Unit>()
            val policy = CompletableDeferred<Boolean>()
            val job = launch {
                collectCurrentSongMetadata(flowOf(Song("old", true)), { current == "old" },
                    { entered.complete(Unit); policy.await() }, Song::explicit, { stopped++ }, { published += it })
            }
            try {
                entered.await(); current = "replacement"; policy.complete(false); job.join()
                assertEquals(0, stopped)
                assertTrue(published.isEmpty())
            } finally { policy.cancel(); job.cancelAndJoin() }
        }
    }

    @Test fun sameIdReplacementCannotReceiveThePreviousOwnersMetadata() = runBlocking {
        withTimeout(5_000) {
            var generation = 1
            val published = mutableListOf<Song>()
            val entered = CompletableDeferred<Unit>()
            val policy = CompletableDeferred<Boolean>()
            val job = launch {
                collectCurrentSongMetadata(flowOf(Song("same-id", false)), { generation == 1 },
                    { entered.complete(Unit); policy.await() }, Song::explicit, { fail("Not explicit") }, { published += it })
            }
            try {
                entered.await(); generation = 2; policy.complete(true); job.join()
                assertTrue(published.isEmpty())
            } finally { policy.cancel(); job.cancelAndJoin() }
        }
    }

    @Test fun cancellationStillBlocksAProviderThatReturnsAfterCancellation() = runBlocking {
        withTimeout(5_000) {
            var stopped = 0
            val entered = CompletableDeferred<Unit>()
            val policy = CompletableDeferred<Boolean>()
            val job = launch {
                collectCurrentSongMetadata(flowOf(Song("old", true)), { true },
                    { entered.complete(Unit); withContext(NonCancellable) { policy.await() } }, Song::explicit,
                    { stopped++ }, { fail("Cancelled metadata was published") })
            }
            try {
                entered.await(); job.cancel(); policy.complete(false); job.join()
                assertEquals(0, stopped)
            } finally { policy.cancel(); job.cancelAndJoin() }
        }
    }

    @Test fun currentExplicitContentIsBlockedWithoutPublishingIt() = runBlocking {
        var stopped = 0
        val published = mutableListOf<Song>()
        collectCurrentSongMetadata(flowOf(Song("current", true)), { true }, { false }, Song::explicit,
            { stopped++ }, { published += it })
        assertEquals(1, stopped)
        assertTrue(published.isEmpty())
    }

    @Test fun allowedCurrentContentIsPublishedWithoutStopping() = runBlocking {
        val song = Song("current", true)
        val published = mutableListOf<Song>()
        collectCurrentSongMetadata(flowOf(song), { true }, { true }, Song::explicit,
            { fail("Allowed content was stopped") }, { published += it })
        assertEquals(listOf(song), published)
    }

    @Test fun newerRowCancelsTheOldPolicyReadAndPublishesOnlyItsOwnMetadata() = runBlocking {
        withTimeout(5_000) {
            val rows = Channel<Song>(Channel.UNLIMITED)
            val reads = Channel<PolicyRead>(Channel.UNLIMITED)
            val published = Channel<Song>(Channel.UNLIMITED)
            var stopped = 0
            val job = launch {
                collectCurrentSongMetadata(rows.consumeAsFlow(), { true }, {
                    PolicyRead(currentCoroutineContext()[Job]!!).also { reads.send(it) }.result.await()
                }, Song::explicit, { stopped++ }, { published.trySend(it) })
            }
            try {
                rows.send(Song("current", true)); val old = reads.receive()
                val newer = Song("current", false)
                rows.send(newer); val fresh = reads.receive()
                assertFalse(old.owner.isActive)
                old.result.complete(false); fresh.result.complete(true)
                assertEquals(newer, published.receive())
                rows.close(); job.join()
                assertEquals(0, stopped)
                assertNull(published.tryReceive().getOrNull())
            } finally { rows.close(); job.cancelAndJoin() }
        }
    }
}
