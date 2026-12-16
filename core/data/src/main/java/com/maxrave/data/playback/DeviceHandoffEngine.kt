package com.maxrave.data.playback

import com.maxrave.common.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Adapts the existing shared player to the device-independent transfer protocol. */
class DeviceHandoffEngine(
    private val handler: () -> MediaPlayerHandler,
    private val connect: suspend () -> Unit,
    private val confirmPlaying: suspend () -> Unit = {},
) : HandoffPlaybackEngine {
    private var originalTracks: List<Track>? = null
    private var tracks = emptyList<HandoffTrack>()
    private var queueRevision = ""

    private fun updateTracks(player: MediaPlayerHandler) {
        val source = player.queueData.value?.data?.listTracks.orEmpty()
        if (source === originalTracks && source.size == tracks.size) return
        originalTracks = source
        tracks = source.map { it.toHandoffTrack() }
        queueRevision = HandoffQueue(tracks, HandoffFrame(-1, 0, false)).revision
    }

    override suspend fun revision() = withContext(Dispatchers.Main.immediate) {
        updateTracks(handler()); queueRevision
    }

    override suspend fun identity() = withContext(Dispatchers.Main.immediate) {
        val current = handler(); updateTracks(current)
        "${current.queueEpoch}:$queueRevision"
    }

    override suspend fun capture() = withContext(Dispatchers.Main.immediate) {
        val handler = handler()
        updateTracks(handler)
        val data = handler.queueData.value?.data
        val player = handler.player
        val index = player.currentMediaItemIndex
        val order = if (player.shuffleModeEnabled) {
            check(player.mediaItemCount == tracks.size) { "Wait for the queue to finish loading, or turn off shuffle before transferring playback." }
            player.playbackOrder()
        } else emptyList()
        HandoffQueue(tracks, HandoffFrame(index, player.currentPosition.coerceAtLeast(0),
            player.playWhenReady && player.playbackState != PlayerConstants.STATE_ENDED),
            player.shuffleModeEnabled, player.repeatMode, data?.playlistId.orEmpty(), data?.playlistName.orEmpty(), order)
    }

    override suspend fun prepare(queue: HandoffQueue) = withContext(Dispatchers.Main.immediate) {
        connect()
        val handler = handler()
        val rows = queue.tracks.map(HandoffTrack::toTrack)
        handler.prepareTransferredQueue(QueueData.Data(rows, rows[queue.frame.index],
            queue.playlistId.ifBlank { null }, queue.playlistName.ifBlank { null }, PlaylistType.PLAYLIST),
            queue.frame.index, queue.frame.positionMs, queue.shuffle, queue.repeat, queue.shuffleOrder)
        awaitHandoffReady(handler)
        check(!handler.player.playWhenReady && !handler.player.isPlaying) { "The destination unexpectedly started audio while preparing." }
    }

    override suspend fun pause() = withContext(Dispatchers.Main.immediate) {
        val player = handler().player
        val intended = player.playWhenReady && player.playbackState != PlayerConstants.STATE_ENDED
        player.pause()
        check(!player.playWhenReady) { "The source did not pause." }
        HandoffFrame(player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0), intended)
    }

    override suspend fun activate(frame: HandoffFrame) = withContext(Dispatchers.Main.immediate) {
        connect()
        val handler = handler()
        val player = handler.player
        check(frame.index in 0 until player.mediaItemCount) { "The playback queue changed." }
        player.playWhenReady = false
        player.seekTo(frame.index, frame.positionMs)
        if (player.playbackState == PlayerConstants.STATE_IDLE) player.prepare()
        awaitHandoffReady(handler)
        if (frame.playWhenReady) {
            player.play()
            withTimeout(10_000) {
                while (!player.isPlaying) {
                    handler.playbackFailure.value?.let { error(it.reason.message) }
                    delay(50)
                }
            }
            confirmPlaying()
            check(player.isPlaying) { "Playback stopped on the destination before it could be confirmed." }
        } else player.pause()
    }

    override suspend fun abandon() = withContext(Dispatchers.Main.immediate) {
        handler().player.let { it.pause(); it.stop() }
    }

    override suspend fun restore(queue: HandoffQueue) = withContext(Dispatchers.Main.immediate) {
        val handler = handler()
        if (queue.tracks.isEmpty()) {
            handler.resetSongAndQueue()
        } else {
            val rows = queue.tracks.map(HandoffTrack::toTrack)
            handler.prepareTransferredQueue(QueueData.Data(rows, rows[queue.frame.index], queue.playlistId.ifBlank { null },
                queue.playlistName.ifBlank { null }, PlaylistType.PLAYLIST), queue.frame.index, queue.frame.positionMs,
                queue.shuffle, queue.repeat, queue.shuffleOrder, preparePlayer = false)
        }
    }
}

internal suspend fun awaitHandoffReady(handler: MediaPlayerHandler) {
    withTimeout(PlaybackHandoff.PREPARATION_TIMEOUT_MS) {
        while (handler.player.playbackState != PlayerConstants.STATE_READY) {
            handler.playbackFailure.value?.let { error(it.reason.message) }
            delay(50)
        }
    }
}

fun Track.toHandoffTrack() = HandoffTrack(videoId, title.take(512), artists?.joinToString { it.name }.orEmpty().take(512),
    thumbnails?.lastOrNull()?.url.orEmpty().take(2048).takeIf { it.startsWith("https://") }.orEmpty(),
    durationSeconds?.coerceIn(0, 604_800) ?: 0, isExplicit)

fun HandoffTrack.toTrack() = Track(album = null, artists = listOf(Artist(null, artist)), duration = null,
    durationSeconds = durationSeconds.takeIf { it > 0 }, isAvailable = true, isExplicit = explicit, likeStatus = null,
    thumbnails = artwork.takeIf { it.isNotEmpty() }?.let { listOf(Thumbnail(512, it, 512)) }, title = title,
    videoId = id, videoType = null, category = null, feedbackTokens = null, resultType = null)
