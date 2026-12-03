package com.maxrave.data.repository

import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.data.model.searchResult.videos.VideosResult
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class AlternativeRecordingSearchTest {
    private val query = "Midnight City M83"
    private val failure = "Couldn’t find other recordings. Try again."
    private val song = SongsResult(null, listOf(Artist(null, "M83")), null, "4:04", 244,
        null, false, "song", null, "Midnight City", "song0000001", null, "")
    private val video = VideosResult(listOf(Artist(null, "M83")), null, "4:04", 244,
        "video", null, "Midnight City", "video000001", null, null, "")
    private fun repository(songs: Flow<Resource<ArrayList<SongsResult>>>, videos: Flow<Resource<ArrayList<VideosResult>>>): SearchRepository =
        mock(SearchRepository::class.java).also {
            `when`(it.getSearchDataSong(query)).thenReturn(songs)
            `when`(it.getSearchDataVideo(query)).thenReturn(videos)
        }

    @Test fun emptySongFlowRetainsSuccessfulVideoResults() = runBlocking {
        val result = findAlternativeRecordings(repository(emptyFlow(), flowOf(Resource.Success(arrayListOf(video)))), query, failure)
        assertEquals(listOf(video.videoId), result.tracks.map { it.videoId })
        assertTrue(result.partial)
    }

    @Test fun thrownVideoParserDoesNotCancelSuccessfulSongs() = runBlocking {
        val result = findAlternativeRecordings(repository(flowOf(Resource.Success(arrayListOf(song))),
            flow { throw IllegalArgumentException("malformed video response") }), query, failure)
        assertEquals(listOf(song.videoId), result.tracks.map { it.videoId })
        assertTrue(result.partial)
    }

    @Test fun synchronousProviderFailureIsIsolatedToo() = runBlocking {
        val repo = repository(emptyFlow(), flowOf(Resource.Success(arrayListOf(video))))
        `when`(repo.getSearchDataSong(query)).thenThrow(IllegalStateException("provider construction failed"))
        assertEquals(video.videoId, findAlternativeRecordings(repo, query, failure).tracks.single().videoId)
    }

    @Test fun timedOutSourceDoesNotDiscardCompletedSibling() = runBlocking {
        val result = findAlternativeRecordings(repository(flow { awaitCancellation() },
            flowOf(Resource.Success(arrayListOf(video)))), query, failure, timeoutMs = 100)
        assertEquals(video.videoId, result.tracks.single().videoId)
        assertTrue(result.partial)
    }

    @Test fun allFailedOrEmptySourcesGiveTheFriendlyRetryMessage() = runBlocking {
        try {
            findAlternativeRecordings(repository(emptyFlow(), flow { throw IllegalStateException("private parser detail") }), query, failure)
            fail("Failed sources must not look like a completed empty search")
        } catch (error: IllegalStateException) { assertEquals(failure, error.message) }
    }

    @Test fun successfulEmptySearchIsARealNoMatchesResult() = runBlocking {
        val result = findAlternativeRecordings(repository(flowOf(Resource.Success(arrayListOf())),
            flowOf(Resource.Success(arrayListOf()))), query, failure)
        assertTrue(result.tracks.isEmpty())
        assertFalse(result.partial)
    }

    @Test fun failedResourceCannotSupplyStaleResults() = runBlocking {
        val result = findAlternativeRecordings(repository(flowOf(Resource.Error("failed", arrayListOf(song))),
            flowOf(Resource.Success(arrayListOf(video)))), query, failure)
        assertEquals(listOf(video.videoId), result.tracks.map { it.videoId })
    }

    @Test fun providerCancellationRemainsCancellation() = runBlocking {
        try {
            findAlternativeRecordings(repository(flow { throw CancellationException("source cancelled") },
                flowOf(Resource.Success(arrayListOf(video)))), query, failure)
            fail("Cancellation must propagate")
        } catch (cancelled: CancellationException) { assertEquals("source cancelled", cancelled.message) }
    }

    @Test fun parentCancellationStopsBothSources() = runBlocking {
        val songStarted = CompletableDeferred<Unit>()
        val videoStarted = CompletableDeferred<Unit>()
        var stopped = 0
        val repo = repository(flow {
            songStarted.complete(Unit)
            try { awaitCancellation() } finally { stopped++ }
        }, flow {
            videoStarted.complete(Unit)
            try { awaitCancellation() } finally { stopped++ }
        })
        val job = launch { findAlternativeRecordings(repo, query, failure) }
        songStarted.await(); videoStarted.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(2, stopped)
    }
}
