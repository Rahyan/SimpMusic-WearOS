package com.maxrave.data.repository

import com.maxrave.data.repository.PlaylistBrowseFixture.append
import com.maxrave.data.repository.PlaylistBrowseFixture.assertMembers
import com.maxrave.data.repository.PlaylistBrowseFixture.initial
import com.maxrave.data.repository.PlaylistBrowseFixture.load
import com.maxrave.data.repository.PlaylistBrowseFixture.member
import com.maxrave.data.repository.PlaylistBrowseFixture.members
import org.junit.Assert.*
import org.junit.Test

class LargeOfflinePlaylistTest {
    @Test fun fiveHundredMembersAreCollectedAcrossPages() {
        val pages = (1..4).map { page -> append("page-$page", (page * 100 + 1..(page + 1) * 100).map { member(it) },
            next = if (page == 4) null else "page-${page + 1}") }
        val playlist = assertMembers(load(initial("500 songs", members(100), memberCursor = "page-1"), *pages.toTypedArray()), 500)
        assertTrue(playlist.isComplete)
        assertEquals("Track 500", playlist.tracks.last().title)
    }
    @Test fun formattedCountOverOneThousandDoesNotDisableOfflineEligibility() {
        val pages = (1..10).map { page -> append("page-$page", (page * 100 + 1..minOf((page + 1) * 100, 1001)).map { member(it) },
            next = if (page == 10) null else "page-${page + 1}") }
        assertTrue(assertMembers(load(initial("1,001 songs", members(100), memberCursor = "page-1"), *pages.toTypedArray()), 1001).isComplete)
    }
    @Test fun missingPageInALargePlaylistDoesNotClaimCompleteness() {
        assertFalse(assertMembers(load(initial("500 songs", members(100))), 100).isComplete)
    }
}
