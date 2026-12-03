package com.maxrave.data.playback

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class CurrentTrackSettingTest {
    private data class Request(val track: ListeningTrack, val owner: Job, val reply: CompletableDeferred<String> = CompletableDeferred())
    private data class Selection(val track: ListeningTrack?, val enabled: Boolean, val offline: Boolean)

    @Test fun reportingEnabledMidSongStartsItsNextMilestoneAtTheActualPosition() {
        assertEquals(120f, reportingStartMilestones(15f, 120_000).last(), 0f)
    }

    @Test fun reportingAtTheBeginningKeepsTheServersInitialMarker() {
        assertEquals(15f, reportingStartMilestones(15f, 2_000).last(), 0f)
    }

    @Test fun invalidReportingMarkersDoNotCreateAnUnreachableNanMilestone() {
        assertEquals(10f, reportingStartMilestones(Float.NaN, 10_000).last(), 0f)
        assertEquals(0f, reportingStartMilestones(-1f, -1).last(), 0f)
    }

    @Test fun delayedProgressCrossingTheDueTimeStillReportsAndSchedulesTheNextInterval() {
        val schedule = WatchTimeSchedule(0, 0)
        assertNull(schedule.update(19_000, 0, 240_000))
        assertEquals(WatchTimeSpan(0, 25_000), schedule.update(25_000, 0, 240_000))
        assertNull(schedule.update(26_000, 0, 240_000))
        assertEquals(WatchTimeSpan(25_000, 47_000), schedule.update(47_000, 0, 240_000))
    }

    @Test fun forwardSeekStartsANewIntervalWithoutClaimingTheSkippedMiddle() {
        val schedule = WatchTimeSchedule(10_000, 0)
        assertNull(schedule.update(15_000, 0, 240_000))
        assertNull(schedule.update(100_000, 1, 240_000))
        val span = schedule.update(121_000, 1, 240_000)!!
        assertEquals(WatchTimeSpan(100_000, 121_000), span)
        assertEquals(listOf(100f, 100f, 121f), span.milestones())
    }

    @Test fun backwardSeekAndAnUnsignalledBackwardJumpBothRestartFromTheNewPosition() {
        val schedule = WatchTimeSchedule(100_000, 0)
        assertNull(schedule.update(110_000, 0, 240_000))
        assertNull(schedule.update(30_000, 1, 240_000))
        assertEquals(WatchTimeSpan(30_000, 51_000), schedule.update(51_000, 1, 240_000))
        assertNull(schedule.update(10_000, 1, 240_000))
        assertEquals(WatchTimeSpan(10_000, 31_000), schedule.update(31_000, 1, 240_000))
    }

    @Test fun earlySongProgressDoesNotMistakeTheServersLaterMarkerForABackwardSeek() {
        val schedule = WatchTimeSchedule(15_000, 0, lastPositionMs = 2_000)
        assertNull(schedule.update(3_000, 0, 240_000))
        assertNull(schedule.update(16_000, 0, 240_000))
        assertEquals(WatchTimeSpan(15_000, 36_000), schedule.update(36_000, 0, 240_000))
    }

    @Test fun endOfTrackFlushesOnlyTheLastPlayedIntervalEvenAfterAForwardSeek() {
        val schedule = WatchTimeSchedule(10_000, 0)
        assertNull(schedule.update(238_000, 1, 240_000))
        assertEquals(WatchTimeSpan(238_000, 240_000), schedule.update(240_000, 1, 240_000))
        assertNull(schedule.update(240_000, 1, 240_000))
    }

    @Test fun staleAndUnknownProgressSamplesDoNotResetTheCurrentInterval() {
        val schedule = WatchTimeSchedule(0, 0)
        assertNull(schedule.update(10_000, 0, 240_000))
        assertNull(schedule.update(9_500, 0, 240_000))
        assertNull(schedule.update(-1, 0, 240_000))
        assertEquals(WatchTimeSpan(0, 21_000), schedule.update(21_000, 0, 240_000))
    }

    private class Harness(scope: CoroutineScope, allowed: Boolean = false, disconnected: Boolean = false, ignoreCancellation: Boolean = false) {
        val track = MutableStateFlow<ListeningTrack?>(ListeningTrack("song", 1))
        val enabled = MutableStateFlow(allowed)
        val offline = MutableStateFlow(disconnected)
        val requests = Channel<Request>(Channel.UNLIMITED)
        val published = Channel<Pair<ListeningTrack, String>>(Channel.UNLIMITED)
        val cancelled = Channel<ListeningTrack>(Channel.UNLIMITED)
        val cleared = Channel<Selection>(Channel.UNLIMITED)
        val failed = Channel<Exception>(Channel.UNLIMITED)
        private val allRequests = mutableListOf<Request>()
        val job = scope.launch {
            runCurrentTrackSetting(track, enabled, offline,
                clear = { cleared.trySend(Selection(track.value, enabled.value, offline.value)) },
                effect = { key ->
                    val request = Request(key, currentCoroutineContext()[Job]!!)
                    allRequests += request
                    requests.send(request)
                    try {
                        if (ignoreCancellation) withContext(NonCancellable) { request.reply.await() } else request.reply.await()
                    } finally {
                        if (!currentCoroutineContext().isActive) cancelled.trySend(key)
                    }
                },
                publish = { key, value -> published.trySend(key to value) },
                onFailure = { failed.trySend(it) })
        }
        suspend fun close() { job.cancel(); allRequests.forEach { it.reply.cancel() }; job.join() }
        suspend fun disabled() { while (cleared.receive().enabled) { } }
    }

    @Test fun enablingDuringTheCurrentSongStartsWithoutATrackChange() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this)
            try {
                h.disabled(); assertNull(h.requests.tryReceive().getOrNull())
                h.enabled.value = true
                val request = h.requests.receive()
                assertEquals(ListeningTrack("song", 1), request.track)
                request.reply.complete("segments")
                assertEquals(request.track to "segments", h.published.receive())
            } finally { h.close() }
        }
    }

    @Test fun disablingDuringASuspendedRequestCancelsItAndAllowsSameTrackReenable() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true)
            try {
                val old = h.requests.receive()
                h.enabled.value = false
                assertEquals(old.track, h.cancelled.receive()); h.disabled()
                old.reply.complete("stale")
                assertNull(h.published.tryReceive().getOrNull())
                h.enabled.value = true
                val retry = h.requests.receive()
                assertEquals(old.track, retry.track)
                retry.reply.complete("fresh")
                assertEquals(retry.track to "fresh", h.published.receive())
            } finally { h.close() }
        }
    }

    @Test fun trackChangeCancelsItsPreviousRequestBeforeStartingTheNext() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true)
            try {
                val a = h.requests.receive()
                h.track.value = ListeningTrack("different-song", 2)
                assertEquals(a.track, h.cancelled.receive())
                val b = h.requests.receive()
                a.reply.complete("wrong track"); b.reply.complete("right track")
                assertEquals(b.track to "right track", h.published.receive())
                assertNull(h.published.tryReceive().getOrNull())
            } finally { h.close() }
        }
    }

    @Test fun repeatedOccurrencesOfTheSameIdStillGetSeparateJobs() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true)
            try {
                val first = h.requests.receive()
                h.track.value = ListeningTrack("song", 2)
                assertEquals(first.track, h.cancelled.receive())
                val repeated = h.requests.receive()
                assertEquals(first.track.videoId, repeated.track.videoId)
                assertNotEquals(first.track.occurrence, repeated.track.occurrence)
                repeated.reply.complete("repeat")
                assertEquals(repeated.track to "repeat", h.published.receive())
            } finally { h.close() }
        }
    }

    @Test fun offlineModeCancelsWorkAndReturningOnlineUsesTheSameCurrentTrack() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true, disconnected = true)
            try {
                h.cleared.receive(); assertNull(h.requests.tryReceive().getOrNull())
                h.offline.value = false
                val request = h.requests.receive()
                h.offline.value = true
                assertEquals(request.track, h.cancelled.receive())
                h.offline.value = false
                val resumed = h.requests.receive()
                assertEquals(request.track, resumed.track)
                resumed.reply.complete("online")
                assertEquals(resumed.track to "online", h.published.receive())
            } finally { h.close() }
        }
    }

    @Test fun aProviderIgnoringCancellationCannotPublishItsLateResponse() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true, ignoreCancellation = true)
            try {
                val stale = h.requests.receive()
                h.track.value = ListeningTrack("new-song", 2)
                // Wait for actual cancellation, rather than guessing scheduler timing.
                while (!stale.owner.isCancelled) yield()
                stale.reply.complete("stale")
                val fresh = h.requests.receive()
                fresh.reply.complete("fresh")
                assertEquals(fresh.track to "fresh", h.published.receive())
                assertNull(h.published.tryReceive().getOrNull())
            } finally { h.close() }
        }
    }

    @Test fun anErrorDoesNotKillThePreferenceObserverOrPreventRetry() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true)
            try {
                h.requests.receive().reply.completeExceptionally(IllegalStateException("request failed"))
                assertEquals("request failed", h.failed.receive().message)
                assertTrue(h.job.isActive)
                h.enabled.value = false; h.disabled(); h.enabled.value = true
                val request = h.requests.receive(); request.reply.complete("retry")
                assertEquals(request.track to "retry", h.published.receive())
            } finally { h.close() }
        }
    }

    @Test fun clearingThePlayerOrClosingTheOwnerCancelsItsCurrentWork() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this, allowed = true)
            try {
                val old = h.requests.receive(); h.track.value = null
                assertEquals(old.track, h.cancelled.receive())
                h.track.value = ListeningTrack("song", 3)
                val current = h.requests.receive(); h.close()
                assertEquals(current.track, h.cancelled.receive())
                assertTrue(h.job.isCancelled); assertNull(h.published.tryReceive().getOrNull())
            } finally { h.close() }
        }
    }
}
