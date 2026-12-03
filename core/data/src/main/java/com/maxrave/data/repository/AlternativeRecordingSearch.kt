package com.maxrave.data.repository

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/** Each source can fail independently; an empty or broken flow must not cancel usable recordings. */
data class AlternativeRecordingSearchResult(val tracks: List<Track>, val partial: Boolean)

suspend fun findAlternativeRecordings(repository: SearchRepository, query: String, failureMessage: String,
    timeoutMs: Long = 12_000L): AlternativeRecordingSearchResult = coroutineScope {
    require(timeoutMs > 0)
    val songs = async { alternativeSource(timeoutMs) { repository.getSearchDataSong(query) } }
    val videos = async { alternativeSource(timeoutMs) { repository.getSearchDataVideo(query) } }
    val songResult = songs.await()
    val videoResult = videos.await()
    check(songResult is Resource.Success || videoResult is Resource.Success) { failureMessage }
    AlternativeRecordingSearchResult(
        songResult?.takeIf { it is Resource.Success }?.data.orEmpty().map { it.toTrack() } +
            videoResult?.takeIf { it is Resource.Success }?.data.orEmpty().map { it.toTrack() },
        partial = songResult !is Resource.Success || videoResult !is Resource.Success,
    )
}

private suspend fun <T> alternativeSource(timeoutMs: Long, read: () -> Flow<Resource<T>>): Resource<T>? = try {
    withTimeoutOrNull(timeoutMs) { read().firstOrNull() }.also {
        // Some legacy repository flows swallow cancellation inside runCatching.
        currentCoroutineContext().ensureActive()
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    null
}
