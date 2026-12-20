package com.maxrave.media3.history

import java.util.UUID

internal data class ListenTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long?,
)

internal data class ListenTime(val elapsedMs: Long, val utcMs: Long, val offsetMinutes: Int)

// An occurrence survives pauses, buffering and seeks. A span is an uninterrupted period of playback.
internal data class ListenSpan(
    val id: String,
    val playId: String,
    val profile: String,
    val track: ListenTrack,
    val start: ListenTime,
    val fromMs: Long,
    val toMs: Long,
    val listenedMs: Long,
    val end: String,
)

internal enum class Boundary {
    SEEK, SKIP, COMPLETED, REPEAT, REPLACED, STOP, ERROR, PAUSE, BUFFER, PROFILE, DISABLED, RELEASE;
    val endsPlay get() = this != SEEK && this != PAUSE && this != BUFFER && this != ERROR
}

/**
 * Driven exclusively by the local player, never by remote snapshots or queue preparation.
 * Elapsed time is independent of playback speed, seeks, wall clock corrections and time zones.
 */
internal class ListeningTimeline(
    private val save: (ListenSpan) -> Unit,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private var open: ListenSpan? = null
    private var trackId: String? = null
    private var occurrence: String? = null
    private var pendingHandoff: ((String) -> Unit)? = null
    val playId get() = occurrence
    val playing get() = open != null

    // A paused or buffering transfer can commit before its first audible frame. Keep only
    // the join operation in memory until real playback begins on this exact queue entry.
    fun handoff(incoming: Boolean, link: (String) -> Unit) {
        val play = occurrence
        if (play != null) link(play)
        else if (incoming && trackId != null) pendingHandoff = link
    }

    fun update(
        profile: String,
        track: ListenTrack?,
        playing: Boolean,
        positionMs: Long,
        time: ListenTime,
        boundary: Boundary? = null,
        previousPositionMs: Long = positionMs,
    ) {
        val changed = track?.id != trackId
        val reason = when {
            open?.let { it.profile != profile } == true -> Boundary.PROFILE
            boundary != null -> boundary
            changed -> Boundary.REPLACED
            !playing -> Boundary.PAUSE
            else -> null
        }
        if (reason != null) {
            finish(time.elapsedMs, previousPositionMs, reason)
        }
        if (changed) forgetPlay()
        trackId = track?.id
        if (!playing || track == null || open != null) return

        val play = occurrence ?: newId().also { occurrence = it }
        val start = positionMs.coerceAtLeast(0)
        open = ListenSpan(newId(), play, profile, track, time, start, start, 0, "interrupted")
        pendingHandoff?.invoke(play)
        pendingHandoff = null
    }

    fun checkpoint(elapsedMs: Long, positionMs: Long) {
        // In-place replacement limits the tail lost on process death without counting the time twice.
        persist(elapsedMs, positionMs, "interrupted")
    }

    fun finish(elapsedMs: Long, positionMs: Long, reason: Boundary) {
        persist(elapsedMs, positionMs, reason.name.lowercase())
        open = null
        if (reason.endsPlay) forgetPlay()
    }

    private fun forgetPlay() {
        occurrence = null
        pendingHandoff = null
    }

    private fun persist(elapsedMs: Long, positionMs: Long, end: String) {
        val current = open ?: return
        val duration = elapsedMs - current.start.elapsedMs
        if (duration <= 0) return
        save(current.copy(listenedMs = duration, toMs = positionMs.coerceAtLeast(0), end = end))
    }
}
