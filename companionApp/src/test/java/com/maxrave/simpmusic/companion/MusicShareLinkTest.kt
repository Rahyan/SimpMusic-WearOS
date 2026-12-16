package com.maxrave.simpmusic.companion

import com.maxrave.common.CatalogKind
import com.maxrave.common.CatalogOperation
import org.junit.Assert.*
import org.junit.Test

class MusicShareLinkTest {
    private val video = "0123456789_"

    @Test fun sharedIdentifiersWorkWithoutResolvingAnyExternalShortener() {
        listOf("https://song.link/y/$video", "Track — Artist https://song.link/y/$video?utm_source=share",
            "https://www.youtube.com/embed/$video", "https://music.youtube.com/watch?v=$video&t=11s").forEach {
            val track = checkNotNull(parseMusicShareLink(it))
            assertEquals(video, track.id)
            assertTrue(track.canDownloadFromPhone())
        }
        listOf("https://music.youtube.com/browse/VLPL_test", "https://www.youtube.com/watch?list=PL_test").forEach {
            val playlist = checkNotNull(parseMusicShareLink(it))
            assertEquals("PL_test", playlist.id)
            assertTrue(playlist.canDownloadFromPhone())
        }
    }

    @Test fun appLocalAndPersonalListsDoNotCrossPlayers() {
        listOf("local_12", "mix_running", "downloads_all", "VLlocal_12").forEach {
            assertNull(parseMusicShareLink("https://music.youtube.com/playlist?list=$it"))
        }
        listOf("LM", "WL", "RDAMVM$video", "local_12", "mix_running", "downloads_all").forEach {
            assertFalse(com.maxrave.common.CatalogItem(CatalogKind.PLAYLIST, it, "Test").canDownloadFromPhone())
        }
    }

    @Test fun unsafeOrAmbiguousProviderPathsAreRejected() {
        listOf("https://song.link/s/$video", "https://song.link/y/$video/other", "https://song.link/playlist?list=PL123",
            "https://song.link.evil.test/y/$video", "https://song.link/y/123", "https://youtu.be/x/y?list=PL123",
            "https://song.link@evil.test/y/$video", "https://song.link/y/%2F$video").forEach {
            assertNull(it, parseMusicShareLink(it))
        }
    }

    @Test fun youtubeMusicAndShortLinksResolveTheSameSong() {
        listOf("https://music.youtube.com/watch?v=$video&si=tracking", "https://youtu.be/$video?si=tracking",
            "https://www.youtube.com/watch?v=$video", "https://m.youtube.com/shorts/$video", "https://youtube.com/live/$video").forEach {
            val item = checkNotNull(parseMusicShareLink(it))
            assertEquals(CatalogKind.SONG, item.kind)
            assertEquals(video, item.id)
        }
    }

    @Test fun sharedTitleAndPunctuationAreNotTreatedAsPartOfTheUrl() {
        assertEquals(video, parseMusicShareLink("Listen to this track: https://youtu.be/$video.\nA track title")?.id)
    }

    @Test fun playlistLinkPreservesMembershipIdentifier() {
        val item = checkNotNull(parseMusicShareLink("https://music.youtube.com/playlist?list=PL_example-123&si=tracking"))
        assertEquals(CatalogKind.PLAYLIST, item.kind)
        assertEquals("PL_example-123", item.id)
    }

    @Test fun songLinkWithPlaylistContextStillChoosesTheSharedSong() {
        assertEquals(CatalogKind.SONG, parseMusicShareLink("https://youtube.com/watch?v=$video&list=PL_example")?.kind)
    }

    @Test fun lookalikeHostsCredentialsPortsAndArbitrarySchemesAreRejected() {
        listOf("https://youtube.com.example.org/watch?v=$video", "https://youtube.com@evil.example/watch?v=$video",
            "https://evil.example@youtube.com/watch?v=$video", "https://youtube.com:444/watch?v=$video",
            "file:///watch?v=$video", "javascript:alert(1)", "https://example.org/?url=https%3A%2F%2Fyoutube.com%2Fwatch%3Fv%3D$video").forEach {
            assertNull(it, parseMusicShareLink(it))
        }
    }

    @Test fun invalidOrConflictingIdentifiersCannotSelectADifferentTrack() {
        listOf("https://youtube.com/watch?v=$video&v=abcdefghijk", "https://youtu.be/short",
            "https://youtube.com/playlist?list=../escape", "https://youtube.com/watch?v=%ZZ", "x".repeat(16_385)).forEach {
            assertNull(it, parseMusicShareLink(it))
        }
    }

    @Test fun longPastedLinksAreNotLimitedByTheTextSearchBudget() {
        val link = "https://music.youtube.com/playlist?si=" + "x".repeat(300) + "&list=PL_long_link"
        val request = musicInputRequest(link, CatalogKind.SONG)
        assertEquals(CatalogOperation.OPEN, request.operation)
        assertEquals(CatalogKind.PLAYLIST, request.item?.kind)
        assertEquals("PL_long_link", request.item?.id)
    }

    @Test fun textSearchStillRequiresABoundedQueryAndPreservesCategory() {
        val request = musicInputRequest("  AZ The Format  ", CatalogKind.ALBUM)
        assertEquals("AZ The Format", request.query)
        assertEquals(CatalogKind.ALBUM, request.kind)
        listOf("", "   ", "x".repeat(201)).forEach {
            assertThrows(IllegalArgumentException::class.java) { musicInputRequest(it, CatalogKind.SONG) }
        }
    }

    @Test fun invalidLinksDoNotBecomeSearchQueries() {
        listOf("https://example.com/watch?v=$video", "https://youtube.com/watch?v=short").forEach {
            val error = assertThrows(IllegalArgumentException::class.java) { musicInputRequest(it, CatalogKind.SONG) }
            assertTrue(error.message.orEmpty().contains("link"))
        }
    }

    @Test fun oversizedSharedTextCannotHideAValidLink() {
        assertThrows(IllegalArgumentException::class.java) {
            musicInputRequest("https://youtu.be/$video " + "x".repeat(MAX_MUSIC_INPUT_LENGTH), CatalogKind.SONG)
        }
    }
}
