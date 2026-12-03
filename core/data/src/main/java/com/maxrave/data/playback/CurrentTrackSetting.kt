package com.maxrave.data.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class ListeningTrack(val videoId: String, val occurrence: Long)

internal fun reportingStartMilestones(serverMarker: Float, positionMs: Long): ArrayList<Float> =
    arrayListOf(0f, 5.54f, maxOf(serverMarker.takeIf { it.isFinite() && it >= 0 } ?: 0f, positionMs.coerceAtLeast(0) / 1000f))

internal data class WatchTimeSpan(val startMs: Long, val endMs: Long) {
    // The tracking endpoint pairs adjacent milestones. The zero-length first pair
    // lets us send one actually played interval without bridging a seek.
    fun milestones(): ArrayList<Float> = arrayListOf(startMs / 1000f, startMs / 1000f, endMs / 1000f)
}

/** Progress can arrive late. Explicit seeks and backward jumps begin a new contiguous interval. */
internal class WatchTimeSchedule(startPositionMs: Long, initialSeek: Long, lastPositionMs: Long = startPositionMs) {
    private var start = startPositionMs.coerceAtLeast(0)
    private var previous = lastPositionMs.coerceAtLeast(0)
    private var seek = initialSeek

    fun update(positionMs: Long, seekGeneration: Long, durationMs: Long): WatchTimeSpan? {
        if (positionMs < 0) return null
        val position = if (durationMs > 0) positionMs.coerceAtMost(durationMs) else positionMs
        if (seekGeneration != seek || position < previous - 1_500) {
            seek = seekGeneration
            start = position
            previous = position
            return null
        }
        // A queued pre-seek/progress sample can trail the player's immediate position slightly.
        if (position < previous) return null
        previous = position
        if (position <= start) return null
        val nearEnd = durationMs > 0 && position >= (durationMs - 1_000).coerceAtLeast(0)
        if (position - start < 20_230 && !nearEnd) return null
        return WatchTimeSpan(start, position).also { start = position }
    }
}

/** Each request belongs to one enabled, online occurrence; a late cancelled response is never published. */
internal suspend fun <T : Any, R> runCurrentTrackSetting(
    tracks: Flow<T?>,
    enabled: Flow<Boolean>,
    offline: Flow<Boolean>,
    clear: () -> Unit,
    effect: suspend (T) -> R,
    publish: (T, R) -> Unit,
    onFailure: (Exception) -> Unit,
) {
    combine(tracks, enabled, offline) { track, allowed, disconnected ->
        track.takeIf { allowed && !disconnected }
    }.distinctUntilChanged().collectLatest { track ->
        clear()
        if (track != null) try {
            val result = effect(track)
            currentCoroutineContext().ensureActive()
            publish(track, result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure(failure)
        }
    }
}
