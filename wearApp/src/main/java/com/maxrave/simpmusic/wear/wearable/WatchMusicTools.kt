package com.maxrave.simpmusic.wear.wearable

import android.content.Context
import com.maxrave.common.*
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.offline.OfflineMixes
import com.maxrave.simpmusic.wear.offline.OfflinePlaylists
import com.maxrave.simpmusic.wear.tile.MusicShortcuts
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext

internal class WatchMusicTools(private val context: Context) {
    private val playlists: LocalPlaylistRepository get() = GlobalContext.get().get()
    private val songs: SongRepository get() = GlobalContext.get().get()
    private val catalog by lazy { WatchCatalog(context) }
    private fun item(id: Long, title: String, size: Int, art: String?) = CatalogItem(CatalogKind.PLAYLIST, "local_$id", title, "$size tracks", art.orEmpty())

    suspend fun execute(payload: JSONObject): JSONObject {
        val operation = MusicToolOperation.valueOf(payload.getString("operation"))
        val result = when (operation) {
            MusicToolOperation.ACCOUNTS -> com.maxrave.simpmusic.wear.auth.WatchAccountProfiles(context).list()
            MusicToolOperation.SELECT_ACCOUNT -> com.maxrave.simpmusic.wear.auth.WatchAccountProfiles(context).select(payload)
            MusicToolOperation.DOWNLOADS -> com.maxrave.simpmusic.wear.offline.WatchDownloads(context).status(payload)
            MusicToolOperation.DOWNLOAD_ACTION -> com.maxrave.simpmusic.wear.offline.WatchDownloads(context).action(payload)
            MusicToolOperation.DOWNLOAD_VERSIONS -> com.maxrave.simpmusic.wear.offline.WatchDownloads(context).versions(payload)
            MusicToolOperation.DOWNLOAD_REPLACE -> com.maxrave.simpmusic.wear.offline.WatchDownloads(context).replace(payload)
            MusicToolOperation.PLAYLISTS -> {
                val all = playlists.getAllLocalPlaylists().first().sortedByDescending { it.id }
                JSONObject().put("notice", if (all.size > 100) "Showing the 100 newest local playlists." else "").put("playlists", JSONArray().also { array ->
                all.take(100).forEach { p -> array.put(JSONObject()
                    .put("id", p.id).put("item", item(p.id, p.title, p.tracks.orEmpty().size, p.thumbnail).toJson())
                    .put("revision", localPlaylistRevision(p.title, p.tracks.orEmpty(), p.youtubePlaylistId))
                    .put("editable", p.youtubePlaylistId == null && p.tracks.orEmpty().size <= 100)) }
            })
            }
            MusicToolOperation.PLAYLIST -> playlist(payload.getLong("id"))
            MusicToolOperation.CREATE_PLAYLIST, MusicToolOperation.SAVE_PLAYLIST -> {
                val edit = PlaylistEdit.fromJson(payload)
                val tracks = edit.tracks.map { id ->
                    songs.getSongById(id).first() ?: catalog.resolveTracks(CatalogItem(CatalogKind.SONG, id, "Track")).single().toSongEntity()
                }
                playlists.saveEditablePlaylist(edit.id, edit.title, tracks, edit.revision, operation == MusicToolOperation.CREATE_PLAYLIST)
                catalog.clear(); OfflinePlaylists(context).requestRefresh()
                playlist(edit.id)
            }
            MusicToolOperation.ADD_TO_PLAYLIST -> {
                val id = payload.getLong("id")
                val current = playlists.getAllLocalPlaylists().first().firstOrNull { it.id == id } ?: error("Playlist removed. Refresh your library.")
                require(current.youtubePlaylistId == null) { "Choose a local playlist." }
                val added = catalog.resolveTracks(CatalogItem.fromJson(payload.getJSONObject("item")))
                val ids = current.tracks.orEmpty()
                require(ids.size + added.size <= 100) { "Choose up to 100 tracks per playlist." }
                val old = ids.map { songs.getSongById(it).first() ?: error("Playlist details are incomplete.") }
                playlists.saveEditablePlaylist(id, current.title, old + added.map { it.toSongEntity() }, payload.getString("revision"), false)
                catalog.clear(); OfflinePlaylists(context).requestRefresh(); playlist(id)
            }
            MusicToolOperation.DELETE_PLAYLIST -> {
                playlists.deleteEditablePlaylist(payload.getLong("id"), payload.getString("revision"))
                OfflinePlaylists(context).unpin("local_${payload.getLong("id")}")
                catalog.clear(); JSONObject().put("removed", true)
            }
            MusicToolOperation.SHORTCUTS -> shortcuts()
            MusicToolOperation.SET_SHORTCUT -> {
                MusicShortcuts(context).set(payload.getInt("slot"), payload.optJSONObject("item")?.let(CatalogItem::fromJson))
                shortcuts()
            }
            MusicToolOperation.MIXES -> mixes()
            MusicToolOperation.SAVE_MIX -> { OfflineMixes(context).save(payload); mixes() }
            MusicToolOperation.DELETE_MIX -> { OfflineMixes(context).remove(payload.getString("id"), payload.getString("revision")); mixes() }
            MusicToolOperation.REFRESH_MIX -> { OfflineMixes(context).requestRefresh(payload.getString("id")); mixes() }
        }
        require(result.toString().toByteArray(Charsets.UTF_8).size <= 80_000) { "This library is too large to load. Open a smaller selection on the watch." }
        return result
    }

    private suspend fun playlist(id: Long): JSONObject {
        val p = playlists.getAllLocalPlaylists().first().firstOrNull { it.id == id } ?: error("Playlist removed. Refresh your library.")
        val ids = p.tracks.orEmpty()
        val tracks = ids.take(100).mapNotNull { songs.getSongById(it).first()?.takeIf { song -> song.title.isNotBlank() }?.toTrack() }
        return JSONObject().put("id", id).put("title", p.title).put("revision", localPlaylistRevision(p.title, ids, p.youtubePlaylistId))
            .put("editable", p.youtubePlaylistId == null && ids.size <= 100 && ids.size == tracks.size)
            .put("notice", when { p.youtubePlaylistId != null -> "Linked YouTube playlists are read-only here."
                ids.size > 100 -> "This playlist has more than 100 tracks. Edit it on the watch or in the full phone app."
                ids.size != tracks.size -> "Some track details are missing. Refresh before editing."; else -> "" })
            .put("tracks", JSONArray().also { a -> tracks.forEach { t -> a.put(CatalogItem(CatalogKind.SONG, t.videoId, t.title,
                t.artists?.joinToString { it.name }.orEmpty(), t.thumbnails?.lastOrNull()?.url.orEmpty()).toJson()) } })
    }

    private fun shortcuts() = JSONObject().put("shortcuts", JSONArray().also { a ->
        val store = MusicShortcuts(context)
        repeat(4) { index -> a.put(JSONObject().put("slot", index).put("item", store.get(index)?.toJson())) }
    })

    private suspend fun mixes() = JSONObject().put("mixes", JSONArray().also { a ->
        OfflineMixes(context).status().forEach { (mix, ready, playable, message, availableSeconds) ->
            val total = if (mix.pending.isNotEmpty()) mix.pending.size else mix.tracks.size
            a.put(JSONObject().put("id", mix.id).put("title", mix.title).put("artists", mix.artists.joinToString(", "))
                .put("minutes", mix.minutes).put("budgetMb", mix.budgetMb).put("revision", mix.revision)
                .put("ready", ready).put("total", total).put("message", message)
                .put("seconds", availableSeconds).put("canPlay", playable > 0)
                .put("item", CatalogItem(CatalogKind.PLAYLIST, "mix_${mix.id}", mix.title, "Offline mix").toJson()))
        }
    })
}
