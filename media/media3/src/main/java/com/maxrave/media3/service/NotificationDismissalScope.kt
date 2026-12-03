package com.maxrave.media3.service

import com.maxrave.domain.data.player.PlayerConstants
import java.util.UUID

/** Main-thread identity for the playback occurrence shown by a notification. */
internal class NotificationDismissalScope(private val serviceInstance: String = UUID.randomUUID().toString()) {
    private var occurrence = 0L
    private var playbackState = PlayerConstants.STATE_IDLE

    // Advance on every transition, including null/clear and a repeat of the same media ID.
    fun onMediaItemTransition() { occurrence++ }

    fun onPlaybackStateChanged(state: Int) {
        // Preparing an idle/ended recording starts a new attempt without an item transition.
        // A READY -> BUFFERING stall and ordinary pause/resume remain the same attempt.
        if (state == PlayerConstants.STATE_BUFFERING &&
            (playbackState == PlayerConstants.STATE_IDLE || playbackState == PlayerConstants.STATE_ENDED)) occurrence++
        playbackState = state
    }

    fun token(queueEpoch: Long): String = "$serviceInstance:$occurrence:$queueEpoch"

    fun shouldIgnore(isDismissal: Boolean, isStop: Boolean, incomingToken: String?, queueEpoch: Long): Boolean =
        isDismissal && isStop && incomingToken != token(queueEpoch)
}
