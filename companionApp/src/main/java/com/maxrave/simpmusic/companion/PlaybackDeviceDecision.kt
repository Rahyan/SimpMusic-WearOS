package com.maxrave.simpmusic.companion

import com.maxrave.common.WatchPlaybackSnapshot

internal enum class PlaybackDeviceDecision { SHOW, MOVE, CONFIRM }

internal fun WatchPlaybackSnapshot.hasSelectedTrack() = queueSize > 0 && videoId.isNotBlank() && currentIndex in 0 until queueSize

/** A retained queue without a selected player item cannot be handed off. */
internal fun playbackDeviceDecision(source: WatchPlaybackSnapshot?, target: WatchPlaybackSnapshot?, returningFromView: Boolean = false): PlaybackDeviceDecision {
    if (source == null || !source.hasSelectedTrack() || target == null || target.isPlaying) return PlaybackDeviceDecision.SHOW
    if (returningFromView && !source.isPlaying) return PlaybackDeviceDecision.SHOW
    val sameQueue = target.hasSelectedTrack() && source.queueSize == target.queueSize &&
        source.queueRevision.isNotBlank() && source.queueRevision == target.queueRevision
    if (sameQueue) return if (source.isPlaying) PlaybackDeviceDecision.MOVE else PlaybackDeviceDecision.SHOW
    return PlaybackDeviceDecision.CONFIRM
}
