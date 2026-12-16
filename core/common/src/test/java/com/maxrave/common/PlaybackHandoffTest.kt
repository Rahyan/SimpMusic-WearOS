package com.maxrave.common

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PlaybackHandoffTest {
    private val transfer = "transfer_fixture_12345"
    private fun tracks(count: Int) = (0 until count).map { HandoffTrack("%011d".format(it), "Track $it", "Artist $it", durationSeconds = 240) }
    private class Engine(var queue: HandoffQueue, val label: String, val events: MutableList<String>) : HandoffPlaybackEngine {
        var onPrepare: (() -> Unit)? = null
        var suspendPrepare: (suspend () -> Unit)? = null
        var failPrepare = false
        var failActivate = false
        var activations = 0
        var epoch = 0L
        override suspend fun identity() = "$epoch:${queue.revision}"
        override suspend fun capture() = queue
        override suspend fun prepare(queue: HandoffQueue) {
            events += "$label.prepare"
            check(!queue.frame.playWhenReady)
            if (failPrepare) throw IOException("Cannot resolve this recording")
            this.queue = queue
            onPrepare?.invoke()
            suspendPrepare?.invoke()
        }
        override suspend fun pause(): HandoffFrame {
            events += "$label.pause"
            val frame = queue.frame
            queue = queue.copy(frame = frame.copy(playWhenReady = false))
            return frame
        }
        override suspend fun activate(frame: HandoffFrame) {
            events += "$label.activate"
            activations++
            queue = queue.copy(frame = frame)
            if (failActivate) throw IOException("Audio focus denied")
        }
        override suspend fun abandon() {
            events += "$label.abandon"
            queue = queue.copy(frame = queue.frame.copy(playWhenReady = false))
        }
        override suspend fun restore(queue: HandoffQueue) {
            events += "$label.restore"
            this.queue = queue.copy(frame = queue.frame.copy(playWhenReady = false))
        }
    }
    private class Fixture(tracks: List<HandoffTrack>, playing: Boolean = true) {
        val events = mutableListOf<String>()
        val source = Engine(HandoffQueue(tracks, HandoffFrame(tracks.lastIndex, 12345, playing), true, 2, "playlist", "A queue", tracks.indices.reversed().toList()), "source", events)
        val target = Engine(HandoffQueue(emptyList(), HandoffFrame(-1, 0, false)), "target", events)
        val sourceEndpoint = HandoffEndpoint(source) { 100L }
        val targetEndpoint = HandoffEndpoint(target) { 100L }
        val sourcePeer = HandoffPeer { sourceEndpoint.execute("paired-node", it) }
        val targetPeer = HandoffPeer { targetEndpoint.execute("paired-node", it) }
    }

    @Test fun preparePrecedesSourcePauseAndCommitPreservesFullQueue() = runBlocking {
        val f = Fixture(tracks(137))
        val result = movePlayback(f.sourcePeer, f.targetPeer, transfer)
        assertTrue(result.playing)
        assertEquals(listOf("target.prepare", "source.pause", "target.activate"), f.events)
        assertFalse(f.source.queue.frame.playWhenReady)
        assertEquals(f.source.queue.tracks, f.target.queue.tracks)
        assertEquals(HandoffFrame(136, 12345, true), f.target.queue.frame)
        assertTrue(f.target.queue.shuffle)
        assertEquals(2, f.target.queue.repeat)
        assertEquals(f.source.queue.shuffleOrder, f.target.queue.shuffleOrder)
    }

    @Test fun pausedQueueStaysPaused() = runBlocking {
        val f = Fixture(tracks(2), false)
        assertFalse(movePlayback(f.sourcePeer, f.targetPeer, transfer).playing)
        assertFalse(f.target.queue.frame.playWhenReady)
    }

    @Test fun cancelInterruptsPreparationWithoutPausingTheSource() = runBlocking {
        val f = Fixture(tracks(3))
        val entered = CompletableDeferred<Unit>()
        f.target.suspendPrepare = { entered.complete(Unit); awaitCancellation() }
        val transferJob = async { movePlayback(f.sourcePeer, f.targetPeer, transfer) }
        withTimeout(2_000) { entered.await() }
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.targetEndpoint.cancelPreparation("other-node", PlaybackHandoff.request("cancel", transfer)))
        assertFalse(f.targetEndpoint.cancelPreparation("paired-node", PlaybackHandoff.request("cancel", "invalid")))
        assertTrue(transferJob.isActive)
        val cancelled = withTimeout(2_000) {
            f.targetEndpoint.execute("paired-node", PlaybackHandoff.request("cancel", transfer))
        }
        assertEquals("cancelled", cancelled.getString("state"))
        assertTrue(runCatching { transferJob.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.target.queue.frame.playWhenReady)
        assertTrue(f.target.queue.tracks.isEmpty())
    }

    @Test fun handoffLeavesRoomForColdResolutionAndFinalAudioPreparation() {
        assertTrue(PlaybackTimeouts.sourceLookupMs(true) > PlaybackTimeouts.EMBEDDED_LOOKUP_MS)
        assertTrue(PlaybackTimeouts.sourceLookupMs(false) > PlaybackTimeouts.LEGACY_LOOKUP_MS)
        assertTrue(PlaybackTimeouts.DOWNLOAD_LOOKUP_MS > PlaybackTimeouts.SOURCE_LOOKUP_MS)
        assertTrue(PlaybackHandoff.PREPARATION_TIMEOUT_MS >= PlaybackTimeouts.SOURCE_LOOKUP_MS + 8_000)
        assertTrue(PlaybackHandoff.PREPARATION_TIMEOUT_MS >= PlaybackTimeouts.EMBEDDED_LOOKUP_MS + 8_000)
        assertTrue(PlaybackHandoff.stepTimeoutMs("prepare") > PlaybackHandoff.PREPARATION_TIMEOUT_MS)
        assertTrue(PlaybackHandoff.stepTimeoutMs("commit") > PlaybackHandoff.stepTimeoutMs("prepare"))
        assertTrue(PlaybackHandoff.stepTimeoutMs("commit") < 180_000)
    }

    @Test fun completedOrCancelledRepliesCannotArmAnotherIncomingExpiry() {
        assertTrue(PlaybackHandoff.isPendingStep("begin", "receiving"))
        assertTrue(PlaybackHandoff.isPendingStep("begin", "prepared"))
        assertTrue(PlaybackHandoff.isPendingStep("chunk", ""))
        assertTrue(PlaybackHandoff.isPendingStep("prepare", "prepared"))
        for (operation in listOf("begin", "chunk", "prepare", "commit", "cancel")) {
            assertFalse(PlaybackHandoff.isPendingStep(operation, "committed"))
            assertFalse(PlaybackHandoff.isPendingStep(operation, "cancelled"))
        }
    }

    @Test fun aLateExpiryCannotStopACommittedDestination() = runBlocking {
        val f = Fixture(tracks(3))
        movePlayback(f.sourcePeer, f.targetPeer, transfer)
        val expired = f.targetEndpoint.execute("paired-node", PlaybackHandoff.request("expire", transfer))
        assertEquals("committed", expired.getString("state"))
        assertTrue(f.target.queue.frame.playWhenReady)
        assertFalse(f.events.contains("target.abandon"))
        f.targetEndpoint.execute("paired-node", PlaybackHandoff.request("cancel", transfer))
        assertFalse(f.target.queue.frame.playWhenReady)
    }

    @Test fun duplicatesAndCurrentOccurrenceAreRetained() = runBlocking {
        val rows = listOf(tracks(2)[0], tracks(2)[1], tracks(2)[0])
        val f = Fixture(rows)
        movePlayback(f.sourcePeer, f.targetPeer, transfer)
        assertEquals(rows, f.target.queue.tracks)
        assertEquals(2, f.target.queue.frame.index)
    }

    @Test fun destinationFailureLeavesSourcePlaying() = runBlocking {
        val f = Fixture(tracks(2)); f.target.failPrepare = true
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (expected: HandoffException) {
            assertFalse(expected.sourcePaused)
        }
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.events.contains("source.pause"))
    }

    @Test fun latestPositionIsCapturedAfterPreparation() = runBlocking {
        val f = Fixture(tracks(2))
        f.target.onPrepare = { f.source.queue = f.source.queue.copy(frame = HandoffFrame(1, 45000, true)) }
        movePlayback(f.sourcePeer, f.targetPeer, transfer)
        assertEquals(45000, f.target.queue.frame.positionMs)
    }

    @Test fun lostCommitAcknowledgementDoesNotReplayOrResumeSource() = runBlocking {
        val f = Fixture(tracks(2))
        val lossy = HandoffPeer { request ->
            val result = f.targetPeer.request(request)
            if (request.getString("operation") == "commit") throw IOException("Ack lost")
            result
        }
        movePlayback(f.sourcePeer, lossy, transfer)
        assertEquals(1, f.target.activations)
        assertFalse(f.source.queue.frame.playWhenReady)
        assertTrue(f.target.queue.frame.playWhenReady)
    }

    @Test fun commitFailureCancelsDestinationBeforeRestoringSource() = runBlocking {
        val f = Fixture(tracks(2)); f.target.failActivate = true
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (expected: HandoffException) {
            assertFalse(expected.sourcePaused)
        }
        assertEquals(listOf("target.prepare", "source.pause", "target.activate", "target.abandon", "target.restore", "source.activate"), f.events)
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.target.queue.frame.playWhenReady)
    }

    @Test fun unreachableDestinationAfterCommitKeepsSourcePaused() = runBlocking {
        val f = Fixture(tracks(2)); var unreachable = false
        val lossy = HandoffPeer { request ->
            if (unreachable) throw IOException("Disconnected")
            val reply = f.targetPeer.request(request)
            if (request.getString("operation") == "commit") { unreachable = true; throw IOException("Ack lost") }
            reply
        }
        try { movePlayback(f.sourcePeer, lossy, transfer); fail() } catch (expected: HandoffException) {
            assertTrue(expected.sourcePaused)
        }
        assertFalse(f.source.queue.frame.playWhenReady)
        assertTrue(f.target.queue.frame.playWhenReady)
    }

    @Test fun changingSourceQueueDuringPrepareAbortsWithoutPausingIt() = runBlocking {
        val f = Fixture(tracks(3))
        f.target.onPrepare = { f.source.queue = f.source.queue.copy(tracks = f.source.queue.tracks.reversed()) }
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (expected: HandoffException) {
            assertFalse(expected.sourcePaused)
        }
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.target.queue.frame.playWhenReady)
    }

    @Test fun activelyPlayingDestinationIsNotReplaced() = runBlocking {
        val f = Fixture(tracks(2)); val original = HandoffQueue(tracks(7), HandoffFrame(1, 800, true))
        f.target.queue = original
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (_: HandoffException) { }
        assertSame(original, f.target.queue)
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun pagesAreByteBoundedForMultibyteMetadata() {
        val rows = tracks(40).map { it.copy(title = "音".repeat(512), artist = "楽".repeat(512), artwork = "https://example.com/" + "a".repeat(1900)) }
        val page = handoffPage(rows, 0)
        assertTrue(page.length() in 1..39)
        assertTrue(page.toString().toByteArray(Charsets.UTF_8).size <= PlaybackHandoff.PAGE_BYTES)
    }

    @Test fun foreignNodeCannotReadOrCommitAnExistingTransfer() = runBlocking {
        val f = Fixture(tracks(2))
        f.sourcePeer.request(PlaybackHandoff.request("capture", transfer))
        try { f.sourceEndpoint.execute("other-node", PlaybackHandoff.request("page", transfer).put("offset", 0)); fail() }
        catch (_: IllegalStateException) { }
    }

    @Test fun invalidTrackIdentifiersAndMediaUrlsAreRejected() {
        try { HandoffTrack.fromJson(JSONObject().put("id", "https://example.com/audio").put("title", "Track")); fail() }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun cancelRestoresTheDestinationsPreviousPausedQueue() = runBlocking {
        val f = Fixture(tracks(3))
        val previous = HandoffQueue(tracks(8), HandoffFrame(4, 777, false))
        f.target.queue = previous
        f.target.failActivate = true
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (_: HandoffException) { }
        assertEquals(previous, f.target.queue)
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun sameSourceMetadataWithNewQueueGenerationStillAborts() = runBlocking {
        val f = Fixture(tracks(3))
        f.target.onPrepare = { f.source.epoch++ }
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (_: HandoffException) { }
        assertFalse(f.events.contains("source.pause"))
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun sourceTrackTransitionDuringPrepareAborts() = runBlocking {
        val f = Fixture(tracks(3))
        f.target.onPrepare = { f.source.queue = f.source.queue.copy(frame = HandoffFrame(0, 0, true)) }
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (_: HandoffException) { }
        assertTrue(f.source.queue.frame.playWhenReady)
        assertEquals(0, f.source.queue.frame.index)
        assertFalse(f.events.contains("source.pause"))
    }

    @Test fun destinationChangedWhilePagesArriveIsNotReplaced() = runBlocking {
        val f = Fixture(tracks(3))
        val newQueue = HandoffQueue(tracks(5), HandoffFrame(0, 99, false))
        val peer = HandoffPeer { request ->
            val result = f.targetPeer.request(request)
            if (request.getString("operation") == "chunk") f.target.queue = newQueue
            result
        }
        try { movePlayback(f.sourcePeer, peer, transfer); fail() } catch (_: HandoffException) { }
        assertEquals(newQueue, f.target.queue)
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun simultaneousOppositeDirectionTransfersAreRejected() = runBlocking {
        val f = Fixture(tracks(3))
        val header = f.sourcePeer.request(PlaybackHandoff.request("capture", transfer))
        try {
            f.sourceEndpoint.execute("other", PlaybackHandoff.request("begin", "another_transfer_12345").put("header", header))
            fail()
        } catch (_: IllegalStateException) { }
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun lostPauseAcknowledgementRestoresTheSource() = runBlocking {
        val f = Fixture(tracks(3))
        val source = HandoffPeer { request ->
            val result = f.sourcePeer.request(request)
            if (request.getString("operation") == "pause") throw IOException("Pause ack lost")
            result
        }
        try { movePlayback(source, f.targetPeer, transfer); fail() } catch (e: HandoffException) { assertFalse(e.sourcePaused) }
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.target.queue.frame.playWhenReady)
    }

    @Test fun lostFinalHousekeepingAckDoesNotRollBackConfirmedPlayback() = runBlocking {
        val f = Fixture(tracks(3))
        val source = HandoffPeer { request ->
            if (request.getString("operation") == "finish") throw IOException("Finish not delivered")
            f.sourcePeer.request(request)
        }
        assertTrue(movePlayback(source, f.targetPeer, transfer).playing)
        assertTrue(f.target.queue.frame.playWhenReady)
        assertFalse(f.source.queue.frame.playWhenReady)
    }

    @Test fun userCancellationDuringPrepareRestoresThePausedDestination() = runBlocking {
        val f = Fixture(tracks(3))
        val previous = HandoffQueue(tracks(5), HandoffFrame(0, 77, false))
        f.target.queue = previous
        f.target.onPrepare = { throw kotlinx.coroutines.CancellationException("Cancelled by user") }
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() }
        catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(previous, f.target.queue)
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun wholeTransactionReplayDoesNotActivateTwice() = runBlocking {
        val f = Fixture(tracks(3))
        movePlayback(f.sourcePeer, f.targetPeer, transfer)
        movePlayback(f.sourcePeer, f.targetPeer, transfer)
        assertEquals(1, f.target.activations)
        assertFalse(f.source.queue.frame.playWhenReady)
    }

    @Test fun sourceTicketExpiryIsExplicit() = runBlocking {
        val f = Fixture(tracks(3)); var time = 0L
        val endpoint = HandoffEndpoint(f.source) { time }
        endpoint.execute("node", PlaybackHandoff.request("capture", transfer))
        time = 180_001
        try { endpoint.execute("node", PlaybackHandoff.request("pause", transfer)); fail() }
        catch (expected: IllegalStateException) { assertTrue(expected.message.orEmpty().contains("expired")) }
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun tamperedMetadataCannotReachPrepare() = runBlocking {
        val f = Fixture(tracks(3))
        val peer = HandoffPeer { request ->
            if (request.getString("operation") == "chunk") request.getJSONArray("tracks").getJSONObject(0).put("title", "Tampered")
            f.targetPeer.request(request)
        }
        try { movePlayback(f.sourcePeer, peer, transfer); fail() } catch (_: HandoffException) { }
        assertFalse(f.events.contains("target.prepare"))
        assertTrue(f.source.queue.frame.playWhenReady)
    }

    @Test fun incompleteShufflePermutationIsRejected() = runBlocking {
        val f = Fixture(tracks(3))
        f.source.queue = f.source.queue.copy(shuffleOrder = listOf(0, 0, 2))
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() } catch (_: HandoffException) { }
        assertFalse(f.events.contains("target.prepare"))
        assertTrue(f.source.queue.frame.playWhenReady)
    }


    @Test fun cancellationAfterCommitStopsDestinationBeforeResumingSource() = runBlocking {
        val f = Fixture(tracks(3))
        val peer = HandoffPeer { request ->
            val response = f.targetPeer.request(request)
            if (request.getString("operation") == "commit") throw kotlinx.coroutines.CancellationException("User cancelled")
            response
        }
        try { movePlayback(f.sourcePeer, peer, transfer); fail() } catch (_: kotlinx.coroutines.CancellationException) { }
        assertTrue(f.source.queue.frame.playWhenReady)
        assertFalse(f.target.queue.frame.playWhenReady)
        assertTrue(f.events.indexOf("target.abandon") < f.events.indexOf("source.activate"))
    }

    @Test fun failedPausedTransferDoesNotResolveOrPlaySourceAgain() = runBlocking {
        val f = Fixture(tracks(3), false); f.target.failActivate = true
        try { movePlayback(f.sourcePeer, f.targetPeer, transfer); fail() }
        catch (e: HandoffException) { assertFalse(e.sourcePaused) }
        assertEquals(0, f.source.activations)
        assertFalse(f.source.queue.frame.playWhenReady)
        assertFalse(f.target.queue.frame.playWhenReady)
    }

}
