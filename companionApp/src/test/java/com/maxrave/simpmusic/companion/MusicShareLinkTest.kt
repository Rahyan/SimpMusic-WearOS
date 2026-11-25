package com.maxrave.simpmusic.companion

import com.maxrave.common.CatalogKind
import org.junit.Assert.*
import org.junit.Test

class MusicShareLinkTest {
    private val video = "0123456789_"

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
}
