package com.maxrave.common

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PlaybackHandoffTest {
    private val transfer = "transfer_fixture_12345"
    private fun tracks(count: Int) = (0 until count).map { HandoffTrack("%011d".format(it), "Track $it", "Artist $it", durationSeconds = 240) }
    private class Engine(var queue: HandoffQueue, val label: String, val events: MutableList<String>) : HandoffPlaybackEngine {
        var onPrepare: (() -> Unit)? = null
        var failPrepare = false
        var failActivate = false
        var activations = 0
        override suspend fun capture() = queue
        override suspend fun prepare(queue: HandoffQueue) {
            events += "$label.prepare"
            check(!queue.frame.playWhenReady)
            if (failPrepare) throw IOException("Cannot resolve this recording")
            this.queue = queue
            onPrepare?.invoke()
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
    }
    private class Fixture(tracks: List<HandoffTrack>, playing: Boolean = true) {
        val events = mutableListOf<String>()
        val source = Engine(HandoffQueue(tracks, HandoffFrame(tracks.lastIndex, 12345, playing), true, 2, "playlist", "A queue"), "source", events)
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
    }

    @Test fun pausedQueueStaysPaused() = runBlocking {
        val f = Fixture(tracks(2), false)
        assertFalse(movePlayback(f.sourcePeer, f.targetPeer, transfer).playing)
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
        assertEquals(listOf("target.prepare", "source.pause", "target.activate", "target.abandon", "source.activate"), f.events)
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
}
