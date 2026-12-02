package com.maxrave.data.playback

import com.maxrave.common.WearCompanionBridge
import com.maxrave.common.bridgeDigest
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import org.json.JSONArray
import org.json.JSONObject

/** Capture on the player thread. The shared shape keeps controls and monotonic receipts consistent. */
fun MediaPlayerHandler.devicePlaybackSnapshot(volume: Int, maxVolume: Int = 100): JSONObject {
    val current = nowPlayingState.value
    val item = player.currentMediaItem
    val controls = controlState.value
    val tracks = queueData.value?.data?.listTracks.orEmpty()
    val index = player.currentMediaItemIndex
    val start = (index - 10).coerceAtLeast(0)
    val queue = JSONArray()
    tracks.drop(start).take(40).forEachIndexed { offset, track ->
        queue.put(JSONObject().put("index", start + offset).put("videoId", track.videoId)
            .put("title", track.title.take(160)).put("artist", track.artists?.joinToString { it.name }.orEmpty().take(512)))
    }
    val failure = playbackFailure.value?.takeIf { it.mediaId == item?.mediaId }?.reason
    val state = JSONObject().put("generatedAt", System.currentTimeMillis()).put("failure", failure?.name.orEmpty())
        .put("title", (item?.metadata?.title ?: current.songEntity?.title ?: current.track?.title ?: current.mediaItem.metadata.title).orEmpty().take(512))
        .put("artist", (item?.metadata?.artist ?: current.songEntity?.artistName?.joinToString() ?: current.track?.artists?.joinToString { it.name }
            ?: current.mediaItem.metadata.artist).orEmpty().take(512))
        .put("artwork", (item?.metadata?.artworkUri ?: current.songEntity?.thumbnails ?: current.track?.thumbnails?.lastOrNull()?.url).orEmpty().take(2048))
        .put("videoId", item?.mediaId.orEmpty()).put("isPlaying", player.isPlaying)
        .put("isBuffering", failure == null && player.playbackState == PlayerConstants.STATE_BUFFERING)
        .put("positionMs", getProgress().coerceAtLeast(0)).put("durationMs", getPlayerDuration().coerceAtLeast(0))
        .put("canNext", controls.isNextAvailable).put("canPrevious", controls.isPreviousAvailable)
        .put("shuffle", player.shuffleModeEnabled).put("repeatMode", player.repeatMode)
        .put("liked", controls.isLiked)
        .put("queueRevision", bridgeDigest(tracks.joinToString("\n") { it.videoId })).put("queueSize", tracks.size)
        .put("currentIndex", index).put("queue", queue).put("volume", volume).put("maxVolume", maxVolume)
    return JSONObject().put("protocolVersion", WearCompanionBridge.PROTOCOL_VERSION).put("playback", state)
}
