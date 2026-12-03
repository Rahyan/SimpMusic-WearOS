package com.maxrave.data.repository

import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import com.maxrave.common.VersionCandidate
import com.maxrave.common.matchingVersions
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AlternativeRecordingReferenceTest {
    private val id = "K8v_DaCcORQ"
    private val request = CatalogItem(CatalogKind.SONG, id, "Midnight City", "M83", "https://fixture.invalid/request.jpg")
    private fun track(videoId: String = id, title: String = "Known title", artist: String = "Known artist", seconds: Int? = 244) =
        Track(album = null, artists = listOf(Artist(null, artist)), duration = null, durationSeconds = seconds,
            isAvailable = false, isExplicit = false, likeStatus = null,
            thumbnails = listOf(Thumbnail(360, "https://fixture.invalid/known.jpg", 480)),
            title = title, videoId = videoId, videoType = null, category = null, feedbackTokens = null,
            resultType = "song", year = null)

    @Test fun queuedUnavailableTrackNeedsNoFurtherMetadataLookup() = runBlocking {
        val reference = alternativeRecordingReference(request, listOf(track())) {
            error("The original recording must not be resolved when queue metadata is known")
        }
        assertEquals("Known title Known artist", reference.query)
        assertEquals(244, reference.candidate.seconds)
        assertEquals("https://fixture.invalid/known.jpg", reference.source.artwork)
        assertEquals(id, reference.source.id)
    }

    @Test fun localMetadataIsReadOnlyWhenMatchingQueueMetadataIsMissing() = runBlocking {
        var reads = 0
        val reference = alternativeRecordingReference(request, listOf(track(videoId = "abcdefghijk"), track(title = ""))) {
            reads++
            assertEquals(id, it)
            track(title = "Stored title", artist = "Stored artist")
        }
        assertEquals(1, reads)
        assertEquals("Stored title Stored artist", reference.query)
    }

    @Test fun requestMetadataCanSearchWithoutOriginalAvailabilityOrKnownDuration() = runBlocking {
        val reference = alternativeRecordingReference(request, emptyList()) { null }
        assertEquals(request, reference.source)
        assertEquals("Midnight City M83", reference.query)
        assertNull(reference.candidate.seconds)
        assertEquals(listOf("dX3k_QDnzHE"), matchingVersions(reference.candidate,
            listOf(VersionCandidate("dX3k_QDnzHE", "Midnight City", "M83", 244))).map { it.id })
    }

    @Test fun incompleteStoredFieldsKeepTheArtistAndArtworkFromTheRequest() = runBlocking {
        val reference = alternativeRecordingReference(request, listOf(track(artist = "", seconds = 0)
            .copy(thumbnails = emptyList()))) { error("Queue title is already known") }
        assertEquals("M83", reference.candidate.artist)
        assertEquals(request.artwork, reference.source.artwork)
        assertNull(reference.candidate.seconds)
    }

    @Test fun wrongLocalRecordingCannotReplaceTheReferenceMetadata() = runBlocking {
        val reference = alternativeRecordingReference(request, emptyList()) { track(videoId = "abcdefghijk") }
        assertEquals(request, reference.source)
    }

    @Test fun localReadFailureStillAllowsSearchingFromExistingRequestMetadata() = runBlocking {
        val reference = alternativeRecordingReference(request, emptyList()) { throw IllegalStateException("local lookup failed") }
        assertEquals(request, reference.source)
    }

    @Test fun localCancellationIsNeverConvertedIntoAMetadataFallback() = runBlocking {
        try {
            alternativeRecordingReference(request, emptyList()) { throw CancellationException("cancelled reference lookup") }
            fail("Cancellation must propagate")
        } catch (cancelled: CancellationException) { assertEquals("cancelled reference lookup", cancelled.message) }
    }

    @Test fun invalidIdsAndNonSongRequestsAreRejectedBeforeLookup() = runBlocking {
        listOf(request.copy(id = "bad"), request.copy(kind = CatalogKind.ALBUM)).forEach { invalid ->
            try {
                alternativeRecordingReference(invalid, emptyList()) { error("Invalid requests must not perform a lookup") }
                fail("Invalid reference accepted")
            } catch (error: IllegalArgumentException) {
                assertEquals("Choose a valid track to find another recording.", error.message)
            }
        }
    }

    @Test fun completelyMissingTitleHasAnActionableError() = runBlocking {
        try {
            alternativeRecordingReference(request.copy(title = " "), emptyList()) { null }
            fail("A search needs a known title")
        } catch (error: IllegalArgumentException) {
            assertEquals("Track details are missing. Search for the song by name instead.", error.message)
        }
    }
}
