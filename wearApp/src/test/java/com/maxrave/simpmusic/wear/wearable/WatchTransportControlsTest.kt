package com.maxrave.simpmusic.wear.wearable

import com.maxrave.common.WearCompanionBridge
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WatchTransportControlsTest {
    private val actions = listOf(WearCompanionBridge.REMOTE_PLAY_PAUSE, WearCompanionBridge.REMOTE_NEXT, WearCompanionBridge.REMOTE_PREVIOUS)

    @Test fun phoneSelectionRoutesAllTileControlsToPhone() = runBlocking {
        val remote = mutableListOf<String>()
        val controls = WatchTransportControls({ true }, { remote += it }, { error("Must not start the watch") })
        actions.forEach { controls.dispatch(it) }
        assertEquals(actions, remote)
    }

    @Test fun unreachablePhoneNeverFallsBackToTheWatchSpeaker() = runBlocking {
        val controls = WatchTransportControls({ true }, { throw IOException("phone offline") }, { error("Must not start the watch") })
        for (action in actions) {
            try { controls.dispatch(action); fail("Expected unavailable phone") } catch (_: IOException) { }
        }
    }

    @Test fun watchSelectionKeepsLocalTransportWorking() = runBlocking {
        val local = mutableListOf<PlayerEvent>()
        val controls = WatchTransportControls({ false }, { error("Must not contact phone") }, { local += it })
        actions.forEach { controls.dispatch(it) }
        assertEquals(listOf(PlayerEvent.PlayPause, PlayerEvent.Next, PlayerEvent.Previous), local)
    }

    @Test fun selectionIsReadAgainForEachInteraction() = runBlocking {
        var phone = true
        var remote = 0
        var local = 0
        val controls = WatchTransportControls({ phone }, { remote++ }, { local++ })
        controls.dispatch(actions.first())
        phone = false
        controls.dispatch(actions.first())
        assertEquals(1, remote)
        assertEquals(1, local)
    }
}
