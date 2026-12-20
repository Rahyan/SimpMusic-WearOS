package com.maxrave.media3.history

import com.maxrave.common.AccountProfileKey
import org.junit.Assert.*
import org.junit.Test

class ListeningTimelineTest {
    private val song = ListenTrack("ABCDEFGHIJK", "First", "Artist", "Album", 240_000)
    private val other = song.copy(id = "abcdefghijk", title = "Second")
    private val saved = mutableMapOf<String, ListenSpan>()
    private var sequence = 0
    private val timeline = ListeningTimeline({ saved[it.id] = it }, { "id-${++sequence}" })
    private val spans get() = saved.values.toList()

    private fun event(ms: Long, position: Long, playing: Boolean = true, track: ListenTrack? = song,
        reason: Boundary? = null, old: Long = position, profile: String = "guest", utc: Long = ms + 1_700_000_000_000L) {
        timeline.update(profile, track, playing, position, ListenTime(ms, utc, -360), reason, old)
    }

    @Test fun preparingAndPausedQueuesNeverCount() {
        event(0, 0, false)
        event(10_000, 90_000, false, reason = Boundary.SEEK)
        event(12_000, 0, false, other, Boundary.REPLACED)
        event(40_000, 0, false, null, Boundary.STOP)
        assertTrue(saved.isEmpty())
        assertNull(timeline.playId)
    }

    @Test fun countsOnlyPlayingTimeAndSplitsOnPauseAndBuffering() {
        event(100, 0)
        event(1100, 1000, false, reason = Boundary.BUFFER)
        event(2100, 1000, false)
        event(5000, 1000)
        event(8000, 4000, false)
        event(30_000, 4000)
        event(34_000, 8000, false)
        assertEquals(8000L, spans.sumOf { it.listenedMs })
        assertEquals(1, spans.map { it.playId }.distinct().size)
        assertEquals(listOf("buffer", "pause", "pause"), spans.map { it.end })
        assertEquals(-360, spans.last().start.offsetMinutes)
        assertEquals(1_700_000_030_000L, spans.last().start.utcMs)
    }

    @Test fun seekingAndChangingSpeedCannotManufactureTime() {
        event(0, 0)
        event(3000, 220_000, reason = Boundary.SEEK, old = 6000)
        event(4000, 500, reason = Boundary.SEEK, old = 222_000)
        event(5000, 1500, false)
        assertEquals(listOf(6000L, 222000L, 1500L), spans.map { it.toMs })
        assertEquals(listOf(0L, 220000L, 500L), spans.map { it.fromMs })
        assertEquals(5000L, spans.sumOf { it.listenedMs })
        assertEquals(1, spans.map { it.playId }.distinct().size)
    }

    @Test fun skippingRepeatingAndNaturalEndsAreDifferentOccurrences() {
        event(0, 0)
        event(1000, 0, track = other, reason = Boundary.SKIP, old = 1000)
        event(241_000, 0, track = other, reason = Boundary.REPEAT, old = 240_000)
        event(481_000, 0, track = song, reason = Boundary.COMPLETED, old = 240_000)
        event(721_000, 240_000, false, reason = Boundary.COMPLETED)
        assertEquals(listOf("skip", "repeat", "completed", "completed"), spans.map { it.end })
        assertEquals(4, spans.map { it.playId }.distinct().size)
        assertEquals(4, spans.size)
        assertNull(timeline.playId)
    }

    @Test fun checkpointsUpsertAndNeverExtrapolatePastAProcessDeath() {
        event(0, 0)
        timeline.checkpoint(60_000, 60_000)
        timeline.checkpoint(120_000, 120_000)
        assertEquals("interrupted", spans.single().end)
        assertEquals(120_000L, spans.single().listenedMs)
        event(123_000, 123_000, false)
        assertEquals(123_000L, spans.single().listenedMs)
        assertEquals("pause", spans.single().end)
    }

    @Test fun wallClockCorrectionDoesNotProduceExtraListening() {
        event(20_000, 0, utc = 600_000)
        event(28_000, 8000, utc = 5000)
        event(30_000, 10_000, false, utc = 8000)
        assertEquals(10_000L, spans.single().listenedMs)
        assertEquals(600_000L, spans.single().start.utcMs)
    }

    @Test fun profileSwitchAndOptOutStopAtTheirActualBoundaries() {
        event(2000, 10_000)
        event(5000, 13_000, profile = "personal")
        timeline.finish(6400, 14_400, Boundary.DISABLED)
        timeline.checkpoint(60_000, 68_000)
        assertEquals(listOf("guest", "personal"), spans.map { it.profile })
        assertEquals(listOf(3000L, 1400L), spans.map { it.listenedMs })
        assertNotEquals(spans.first().playId, spans.last().playId)
        assertFalse(timeline.playing)
        assertNull(timeline.playId)
    }

    @Test fun pauseRetainsHandoffIdentityButReplacementAndStopDoNot() {
        event(0, 0)
        val first = timeline.playId
        event(1000, 1000, false)
        assertEquals(first, timeline.playId)
        event(5000, 0, false, other, Boundary.REPLACED)
        assertNull(timeline.playId)
        event(6000, 0, track = other)
        assertNotEquals(first, timeline.playId)
        event(7000, 1000, false, other, Boundary.STOP)
        assertNull(timeline.playId)
    }

    @Test fun pausedTransferWaitsForPlaybackAndLinksOnlyOnce() {
        event(0, 1000, false)
        val linked = mutableListOf<String>()
        timeline.handoff(false) { fail("Unplayed queue cannot be a source") }
        timeline.handoff(true) { linked.add(it) }
        event(400, 1000, false, reason = Boundary.BUFFER)
        assertTrue(saved.isEmpty())
        assertTrue(linked.isEmpty())
        event(10_000, 1000)
        event(10_600, 1600, false)
        timeline.handoff(false) { linked.add(it) }
        event(12_000, 1600)
        event(12_500, 2100, false)
        assertEquals(listOf(spans.first().playId, spans.first().playId), linked)
        assertEquals(1100L, spans.sumOf { it.listenedMs })
    }

    @Test fun pausedTransferCannotAttachToAnotherEntryEvenWithTheSameTrackId() {
        event(0, 5000, false)
        timeline.handoff(true) { fail("Replaced destination") }
        event(100, 0, false, reason = Boundary.REPLACED)
        event(150, 0)
        event(400, 250, false)
        assertEquals(250L, spans.single().listenedMs)
    }

    @Test fun zeroLengthAndDuplicateEventsAreIgnored() {
        event(300, 0)
        event(300, 0, false)
        event(500, 0)
        event(600, 100)
        event(900, 400, false)
        event(1200, 400, false)
        assertEquals(400L, spans.single().listenedMs)
    }

    @Test fun invalidIdsAndPlaybackUrlsAreNeverTreatedAsTrackKeys() {
        assertEquals("ABCDEFGHIJK", listeningTrackId("VideoABCDEFGHIJK"))
        assertEquals("Video123456", listeningTrackId("Video123456"))
        assertNull(listeningTrackId("https://example.invalid/ABC"))
        assertNull(listeningTrackId(""))
    }

    @Test fun profilesStayLocalAndAmbiguitySuspendsRecording() {
        val user = AccountProfileKey("example@example.invalid", null)
        val brand = AccountProfileKey(user.identifier, "channel1")
        val personalKey = listeningProfile("salt1", true, listOf(user))!!
        assertFalse(personalKey.contains(user.identifier))
        assertNotEquals(personalKey, listeningProfile("salt2", true, listOf(user)))
        assertNotEquals(personalKey, listeningProfile("salt1", true, listOf(brand)))
        assertEquals("guest", listeningProfile("salt1", false, emptyList()))
        assertNull(listeningProfile("salt1", null, emptyList()))
        assertNull(listeningProfile("salt1", null, listOf(user)))
        assertNull(listeningProfile("salt1", true, listOf(user, brand)))
        assertNull(listeningProfile("salt1", true, emptyList()))
        assertNull(listeningProfile("salt1", false, listOf(user)))
    }
}
