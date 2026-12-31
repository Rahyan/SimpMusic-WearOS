package com.maxrave.data.db

import com.maxrave.common.localPlaylistRevision
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock

/** Exercises the DAO transaction body; Room supplies its database transaction in production. */
class EditablePlaylistTest {
    private class MemoryDao : DatabaseDao by mock(DatabaseDao::class.java) {
        val playlists = mutableMapOf<Long, LocalPlaylistEntity>()
        val songs = mutableMapOf<String, SongEntity>()
        val pairs = mutableListOf<PairSongLocalPlaylist>()
        override suspend fun getLocalPlaylist(id: Long) = playlists[id]
        override suspend fun insertLocalPlaylist(localPlaylist: LocalPlaylistEntity) { playlists.putIfAbsent(localPlaylist.id, localPlaylist) }
        override suspend fun updateLocalPlaylistTitle(title: String, id: Long) { playlists[id] = playlists.getValue(id).copy(title = title) }
        override suspend fun updateLocalPlaylistTracks(tracks: List<String>, id: Long) { playlists[id] = playlists.getValue(id).copy(tracks = tracks) }
        override suspend fun clearLocalPlaylistPairs(id: Long) { pairs.removeAll { it.playlistId == id } }
        override suspend fun insertSongs(songs: List<SongEntity>) = songs.map { insertSong(it) }
        override suspend fun insertPlaylistPairs(pairs: List<PairSongLocalPlaylist>) { this.pairs += pairs }
        override suspend fun insertPairSongLocalPlaylist(pairSongLocalPlaylist: PairSongLocalPlaylist) { pairs += pairSongLocalPlaylist }
        override suspend fun deleteLocalPlaylist(id: Long) { playlists.remove(id); clearLocalPlaylistPairs(id) }
        override suspend fun insertSong(song: SongEntity): Long { songs.putIfAbsent(song.videoId, song); return 1L }
        override suspend fun saveEditablePlaylist(id: Long, title: String, songs: List<SongEntity>, revision: String, create: Boolean) =
            super<DatabaseDao>.saveEditablePlaylist(id, title, songs, revision, create)
        override suspend fun deleteEditablePlaylist(id: Long, revision: String) = super<DatabaseDao>.deleteEditablePlaylist(id, revision)
        override suspend fun appendLocalPlaylistTrack(id: Long, song: SongEntity) = super<DatabaseDao>.appendLocalPlaylistTrack(id, song)
        override suspend fun removeLocalPlaylistTrack(id: Long, videoId: String) = super<DatabaseDao>.removeLocalPlaylistTrack(id, videoId)
    }
    private fun song(n: Int) = SongEntity(videoId = "v" + n.toString().padStart(10, '0'), duration = "3:00", durationSeconds = 180,
        isAvailable = true, isExplicit = false, likeStatus = "INDIFFERENT", title = "Track $n", videoType = "MUSIC_VIDEO_TYPE_ATV", category = null, resultType = null)
    private fun LocalPlaylistEntity.revision() = localPlaylistRevision(title, tracks.orEmpty(), youtubePlaylistId)
    private suspend fun rejected(block: suspend () -> Unit) {
        try { block(); fail("Expected stale or read-only edit to fail") } catch (_: IllegalArgumentException) { }
    }
    @Test fun orderedDuplicatesAreSavedAndExistingSongPreferencesSurvive() = runBlocking {
        val db = MemoryDao(); val a = song(1); val b = song(2)
        db.songs[a.videoId] = a.copy(liked = true, downloadState = 3, totalPlayTime = 1234)
        val result = db.saveEditablePlaylist(1, "Music", listOf(b, a, b), "", true)
        assertEquals(listOf(b.videoId, a.videoId, b.videoId), result.tracks)
        assertEquals(listOf(0, 1, 2), db.pairs.map { it.position })
        assertEquals(result.tracks, db.pairs.map { it.songId })
        assertTrue(db.songs.getValue(a.videoId).liked)
        assertEquals(3, db.songs.getValue(a.videoId).downloadState)
    }
    @Test fun repeatedCreateIsIdempotentButDifferentContentsDoNotOverwrite() = runBlocking {
        val db = MemoryDao(); val initial = db.saveEditablePlaylist(1, "Music", listOf(song(1)), "", true)
        assertEquals(initial, db.saveEditablePlaylist(1, "Music", listOf(song(1)), "", true))
        assertEquals(1, db.pairs.size)
        rejected { db.saveEditablePlaylist(1, "Other", listOf(song(2)), "", true) }
        assertEquals(initial, db.playlists[1])
    }
    @Test fun watchAppendInvalidatesPhoneEditAndDelete() = runBlocking {
        val db = MemoryDao(); val initial = db.saveEditablePlaylist(1, "Music", listOf(song(1)), "", true)
        db.appendLocalPlaylistTrack(1, song(2))
        rejected { db.saveEditablePlaylist(1, "Stale", emptyList(), initial.revision(), false) }
        rejected { db.deleteEditablePlaylist(1, initial.revision()) }
        assertEquals(listOf(song(1).videoId, song(2).videoId), db.playlists.getValue(1).tracks)
        assertEquals(2, db.pairs.size)
    }
    @Test fun largeEditsKeepAllPositionsIncludingRepeatedTracks() = runBlocking {
        val db = MemoryDao()
        val entries = List(569) { song(it % 3) }
        val old = db.saveEditablePlaylist(1, "Large", entries, "", true)
        val updated = db.saveEditablePlaylist(1, "Edited", entries.drop(1).reversed(), old.revision(), false)
        assertEquals(3, db.songs.size)
        assertEquals((0..567).toList(), db.pairs.map { it.position })
        assertEquals(entries.drop(1).reversed().map { it.videoId }, updated.tracks)
        assertEquals(updated.tracks, db.pairs.map { it.songId })
    }
    @Test fun removingOneRepeatedTrackKeepsTheOtherOccurrenceAndPositions() = runBlocking {
        val db = MemoryDao(); db.saveEditablePlaylist(1, "Music", listOf(song(1), song(2), song(1)), "", true)
        db.removeLocalPlaylistTrack(1, song(1).videoId)
        assertEquals(listOf(song(2).videoId, song(1).videoId), db.playlists.getValue(1).tracks)
        assertEquals(listOf(0, 1), db.pairs.map { it.position })
        assertEquals(listOf(song(2).videoId, song(1).videoId), db.pairs.map { it.songId })
    }
    @Test fun linkedPlaylistsCannotBeEditedOrDeleted() = runBlocking {
        val db = MemoryDao(); val linked = LocalPlaylistEntity(id = 1, title = "YouTube", youtubePlaylistId = "PL_test", tracks = listOf(song(1).videoId))
        db.playlists[1] = linked
        rejected { db.saveEditablePlaylist(1, "Changed", emptyList(), linked.revision(), false) }
        rejected { db.deleteEditablePlaylist(1, linked.revision()) }
        assertEquals(linked, db.playlists[1]); assertTrue(db.songs.isEmpty())
    }
    @Test fun deleteKeepsSongsAndTheirDownloads() = runBlocking {
        val db = MemoryDao(); val initial = db.saveEditablePlaylist(1, "Music", listOf(song(1)), "", true)
        db.deleteEditablePlaylist(1, initial.revision())
        assertTrue(db.playlists.isEmpty()); assertTrue(db.pairs.isEmpty()); assertEquals(1, db.songs.size)
    }
}
