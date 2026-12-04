package com.maxrave.simpmusic.wear.wearable

import com.maxrave.common.WearCompanionBridge
import com.maxrave.domain.mediaservice.handler.PlayerEvent

/** Transport buttons use the remembered destination; connection errors never start local audio. */
internal class WatchTransportControls(
    private val phoneSelected: suspend () -> Boolean,
    private val phone: suspend (String) -> Unit,
    private val watch: suspend (PlayerEvent) -> Unit,
) {
    suspend fun dispatch(action: String) {
        val localEvent = when (action) {
            WearCompanionBridge.REMOTE_PLAY_PAUSE -> PlayerEvent.PlayPause
            WearCompanionBridge.REMOTE_NEXT -> PlayerEvent.Next
            WearCompanionBridge.REMOTE_PREVIOUS -> PlayerEvent.Previous
            else -> error("Unknown playback control")
        }
        if (phoneSelected()) phone(action) else watch(localEvent)
    }
}
