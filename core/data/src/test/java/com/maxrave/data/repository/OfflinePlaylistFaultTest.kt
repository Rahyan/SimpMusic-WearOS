package com.maxrave.data.repository

import com.maxrave.data.repository.PlaylistBrowseFixture.append
import com.maxrave.data.repository.PlaylistBrowseFixture.appendWithCarousel
import com.maxrave.data.repository.PlaylistBrowseFixture.assertLoadError
import com.maxrave.data.repository.PlaylistBrowseFixture.assertMembers
import com.maxrave.data.repository.PlaylistBrowseFixture.initial
import com.maxrave.data.repository.PlaylistBrowseFixture.load
import com.maxrave.data.repository.PlaylistBrowseFixture.member
import com.maxrave.data.repository.PlaylistBrowseFixture.members
import com.maxrave.domain.utils.Resource
import io.ktor.http.HttpStatusCode
import org.junit.Assert.*
import org.junit.Test

class OfflinePlaylistFaultTest {
    @Test fun hourLongRecordingsAreNotEstimatedAsOneMinute() {
        val playlist = assertMembers(load(initial("1 song", listOf(member(1, duration = "1:02:03")))), 1)
        assertEquals(3723, playlist.tracks.single().durationSeconds)
    }

    @Test fun aNonNumericDurationDoesNotDiscardTheWholePlaylist() {
        val playlist = assertMembers(load(initial("2 songs", listOf(member(1, duration = "LIVE"), member(2, duration = "3:20")))), 2)
        assertEquals(0, playlist.tracks.first().durationSeconds)
        assertEquals(200, playlist.tracks.last().durationSeconds)
        assertTrue(playlist.isComplete)
    }

    @Test fun aShortPlaylistAndItsRecommendationsRemainSeparateAcrossPages() {
        val result = load(initial("37 songs", members(20), memberCursor = "members-2"),
            appendWithCarousel("members-2", (21..37).map { member(it) }))
        assertTrue(assertMembers(result, 37).isComplete)
    }

    @Test fun aFailedMemberPageCannotBePresentedAsACompleteShortPlaylist() {
        val unavailable = append("members-2", emptyList()).copy(status = HttpStatusCode.ServiceUnavailable)
        assertLoadError(load(initial("37 songs", members(20), memberCursor = "members-2"), unavailable))
    }

    @Test fun aRateLimitedMemberPageCannotBePresentedAsACompleteLargePlaylist() {
        val limited = append("members-2", emptyList()).copy(status = HttpStatusCode.TooManyRequests)
        assertLoadError(load(initial("1,001 songs", members(100), memberCursor = "members-2"), limited))
    }

    @Test fun repeatedContinuationTokensFailInsteadOfLoopingOrAcceptingDuplicatePages() {
        assertLoadError(load(initial("500 songs", members(100), memberCursor = "same-page"),
            append("same-page", (101..200).map { member(it) }, next = "same-page")))
    }

    @Test fun oneUnusableMemberDoesNotMakeTheOtherSongsLookLikeACompletePlaylist() {
        for (missingTitle in listOf(null, "", " ")) {
            val rows = (1..37).map { member(it, title = if (it == 19) missingTitle else "Track $it") }
            val result = load(initial("37 songs", rows))
            assertTrue(result is Resource.Success)
            val playlist = checkNotNull(result.data)
            assertEquals(36, playlist.tracks.size)
            assertFalse(playlist.isComplete)
        }
    }
}
