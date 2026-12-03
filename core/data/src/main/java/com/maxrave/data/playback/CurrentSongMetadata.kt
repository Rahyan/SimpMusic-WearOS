package com.maxrave.data.playback

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** A suspended preference read must not let an old song stop or overwrite its replacement. */
internal suspend fun <T> collectCurrentSongMetadata(
    songs: Flow<T>,
    isCurrent: () -> Boolean,
    explicitContentAllowed: suspend () -> Boolean,
    isExplicit: (T) -> Boolean,
    onBlocked: () -> Unit,
    publish: (T) -> Unit,
) {
    songs.collectLatest { song ->
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return@collectLatest
        val allowed = explicitContentAllowed()
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return@collectLatest
        if (!allowed && isExplicit(song)) onBlocked() else publish(song)
    }
}
