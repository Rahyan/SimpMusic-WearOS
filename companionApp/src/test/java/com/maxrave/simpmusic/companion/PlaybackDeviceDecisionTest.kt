package com.maxrave.simpmusic.companion

import com.maxrave.common.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackDeviceDecisionTest {
    private fun player(revision: String = "queue-a", count: Int = 1, playing: Boolean = false) = WatchPlaybackSnapshot(
        1, "Track", "Artist", "", "dX3k_QDnzHE", playing, false, 17_000, 244_000, false, false,
        revision, count, if (count > 0) 0 else -1, emptyList(), 0, 15)

    @Test fun retainedQueueWithoutSelectedItemNeverOffersTransfer() {
        val emptyPlayer = player(count = 137).copy(videoId = "", currentIndex = -1)
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(emptyPlayer, player()))
    }
    @Test fun unavailableOrEmptyPlayersJustOpenTheView() {
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(null, player()))
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(player(count = 0), player()))
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(player(), null))
    }
    @Test fun returningToAnAlreadyPlayingTargetDoesNotImportAnything() {
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(player("other"), player(playing = true)))
    }
    @Test fun identicalPlayingQueueMovesWithoutAnotherConfirmation() {
        assertEquals(PlaybackDeviceDecision.MOVE, playbackDeviceDecision(player(count = 137, playing = true), player(count = 137)))
    }
    @Test fun identicalPausedQueuesAndViewOnlyReturnsDoNotRestartPlayback() {
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(player(), player()))
        assertEquals(PlaybackDeviceDecision.SHOW, playbackDeviceDecision(player("different"), player(), true))
    }
    @Test fun matchingSongTitleOrVisibleWindowIsNotAFullQueueMatch() {
        assertEquals(PlaybackDeviceDecision.CONFIRM, playbackDeviceDecision(player("queue-a", 137, true), player("queue-b", 137)))
        assertEquals(PlaybackDeviceDecision.CONFIRM, playbackDeviceDecision(player(count = 2), player()))
        assertEquals(PlaybackDeviceDecision.CONFIRM, playbackDeviceDecision(player("", playing = true), player("")))
    }
    @Test fun anInitializedEmptyDestinationOffersToMoveAValidPlayingSource() {
        assertEquals(PlaybackDeviceDecision.CONFIRM, playbackDeviceDecision(player(count = 137, playing = true), player(count = 0)))
    }
    @Test fun viewOnlyReturnDoesNotSuppressANewlyPlayingDifferentSource() {
        assertEquals(PlaybackDeviceDecision.CONFIRM, playbackDeviceDecision(player("new-source", playing = true), player("old-target"), true))
    }

}
