package com.maxrave.data.parser.search

import com.maxrave.kotlinytmusicscraper.models.Album
import com.maxrave.kotlinytmusicscraper.models.Artist
import com.maxrave.kotlinytmusicscraper.models.ArtistItem
import com.maxrave.kotlinytmusicscraper.models.SongItem
import com.maxrave.kotlinytmusicscraper.pages.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MixedSearchResultParserTest {
    private val song = SongItem(
        id = "song0000001",
        title = "Midnight City",
        artists = listOf(Artist("M83", "artist-id")),
        album = Album("Hurry Up, We're Dreaming", "album-id"),
        duration = 244,
        thumbnail = "thumbnail-w120-h120",
        explicit = true,
    )
    private val liveSong = song.copy(id = "song0000002", title = "Midnight City (Live)", duration = 251)
    private val artist = ArtistItem(
        id = "artist-id",
        title = "M83",
        thumbnail = "artist-thumbnail",
        shuffleEndpoint = null,
        radioEndpoint = null,
    )
    private val mixedPage = SearchResult(
        items = listOf(artist, song, artist, liveSong, artist),
        listPodcast = emptyList(),
    )

    @Test
    fun songSearchKeepsValidRecordingsWhenThePageAlsoContainsArtists() {
        val parsed = parseSearchSong(mixedPage)

        assertEquals(listOf(song.id, liveSong.id), parsed.map { it.videoId })
        assertEquals(listOf(song.title, liveSong.title), parsed.map { it.title })
        assertEquals(listOf(244, 251), parsed.map { it.durationSeconds })
        assertEquals("M83", parsed.first().artists?.single()?.name)
        assertEquals("album-id", parsed.first().album?.id)
        assertTrue(parsed.first().isExplicit == true)
        assertTrue(parsed.all { it.resultType == "Song" })
    }

    @Test
    fun videoSearchKeepsValidRecordingsWhenThePageAlsoContainsArtists() {
        val parsed = parseSearchVideo(mixedPage)

        assertEquals(listOf(song.id, liveSong.id), parsed.map { it.videoId })
        assertEquals(listOf(song.title, liveSong.title), parsed.map { it.title })
        assertEquals(listOf(244, 251), parsed.map { it.durationSeconds })
        assertEquals("M83", parsed.first().artists?.single()?.name)
        assertTrue(parsed.all { it.resultType == "Video" })
    }
}
