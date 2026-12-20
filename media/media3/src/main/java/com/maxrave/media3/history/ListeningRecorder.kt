package com.maxrave.media3.history

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.maxrave.common.AccountProfileKey
import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.bridgeDigest
import com.maxrave.common.profileStorageKey
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun listeningProfile(
    salt: String,
    loggedIn: Boolean?,
    selected: List<AccountProfileKey>,
): String? {
    // Selection and sign-in are written separately. Wait out inconsistent or ambiguous state.
    if (loggedIn == null) return null
    if (!loggedIn && selected.isEmpty()) return "guest"
    val profile = selected.singleOrNull()?.takeIf { loggedIn && it.identifier.isNotBlank() } ?: return null
    return bridgeDigest(salt + ":" + profileStorageKey(profile.identifier, profile.pageId))
}

internal fun listeningTrackId(raw: String): String? {
    val id = if (raw.length == 11) raw else raw.removePrefix(MERGING_DATA_TYPE.VIDEO)
    return id.takeIf { CatalogItem.validId(CatalogKind.SONG, it) }
}

/** Media3 batches related transitions. Take one consistent snapshot at the end of the batch. */
internal class ListeningRecorder(
    private val player: Player,
    private val scope: CoroutineScope,
    private val profile: String,
    private val downloaded: (String) -> Boolean,
    save: (ListenSpan, Boolean?) -> Unit,
) : Player.Listener {
    // Cache initialization can stall for seconds. Keep the last known result on Main
    // and leave the column null if a span ends before we have an answer.
    private var local: Boolean? = null
    private var lookup: Job? = null
    private val timeline = ListeningTimeline({ save(it, local) })
    private var timer: Job? = null
    private var transition: Int? = null
    private var discontinuity: Int? = null
    private var oldMs: Long? = null
    fun handoff(incoming: Boolean, link: (String) -> Unit) = timeline.handoff(incoming, link)

    fun start() {
        player.addListener(this)
        sample(null)
    }

    fun stop(reason: Boundary?) {
        player.removeListener(this)
        timer?.cancel()
        lookup?.cancel()
        if (reason != null) timeline.finish(SystemClock.elapsedRealtime(), player.currentPosition, reason)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        transition = reason
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (oldMs == null) oldMs = oldPosition.positionMs
        discontinuity = reason
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (transition == null && discontinuity == null &&
            !events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAY_WHEN_READY_CHANGED)) return
        val boundary = when {
            transition == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> Boundary.REPEAT
            transition == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> Boundary.COMPLETED
            transition == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> Boundary.SKIP
            transition != null -> Boundary.REPLACED
            player.playerError != null -> Boundary.ERROR
            player.playbackState == Player.STATE_ENDED -> Boundary.COMPLETED
            player.playbackState == Player.STATE_IDLE -> Boundary.STOP
            discontinuity != null -> Boundary.SEEK
            player.playbackState == Player.STATE_BUFFERING -> Boundary.BUFFER
            else -> null
        }
        sample(boundary)
        transition = null
        discontinuity = null
        oldMs = null
    }

    private fun sample(boundary: Boundary?) {
        val elapsed = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val track = player.currentMediaItem?.let { item ->
            val id = listeningTrackId(item.mediaId) ?: return@let null
            val metadata = item.mediaMetadata
            ListenTrack(id, metadata.title?.toString().orEmpty().take(512),
                metadata.artist?.toString().orEmpty().take(512), metadata.albumTitle?.toString().orEmpty().take(512),
                player.duration.takeIf { it > 0 })
        }
        val position = player.currentPosition
        val previousPlay = timeline.playId
        timeline.update(profile, track, player.isPlaying && !player.isPlayingAd, position,
            ListenTime(elapsed, now, TimeZone.getDefault().getOffset(now) / 60_000), boundary, oldMs ?: position)
        if (track != null && timeline.playing && previousPlay != timeline.playId) {
            lookup?.cancel()
            local = null
            lookup = scope.launch {
                local = withContext(Dispatchers.IO) { runCatching { downloaded(track.id) }.getOrNull() }
            }
        }
        if (!timeline.playing) {
            timer?.cancel()
            timer = null
        } else if (timer == null) {
            // No wake lock, alarm or per-second database writes. A killed process leaves a bounded span.
            timer = scope.launch {
                while (timeline.playing) {
                    delay(60_000)
                    timeline.checkpoint(SystemClock.elapsedRealtime(), player.currentPosition)
                }
            }
        }
    }
}
