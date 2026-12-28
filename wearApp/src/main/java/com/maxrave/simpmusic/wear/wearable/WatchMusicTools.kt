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
                JSONObject().put("copyPreview", true).put("notice", if (all.size > 100) "Showing the 100 newest local playlists." else "").put("playlists", JSONArray().also { array ->
                all.take(100).forEach { p -> array.put(JSONObject()
                    .put("id", p.id).put("item", item(p.id, p.title, p.tracks.orEmpty().size, p.thumbnail).toJson())
                    .put("revision", localPlaylistRevision(p.title, p.tracks.orEmpty(), p.youtubePlaylistId))
                    .put("editable", p.youtubePlaylistId == null && p.tracks.orEmpty().size <= if (payload.optBoolean("paged")) MAX_EDIT_TRACKS else 100)) }
            })
            }
            MusicToolOperation.PREVIEW_PLAYLIST_ADD -> {
                val source = catalog.previewCopy(CatalogItem.fromJson(payload.getJSONObject("item")))
                JSONObject().put("count", source.tracks.size).put("partial", source.partial).put("sourceRevision", source.revision)
            }
            MusicToolOperation.PLAYLIST -> playlist(payload.getLong("id"), payload)
            MusicToolOperation.CREATE_PLAYLIST, MusicToolOperation.SAVE_PLAYLIST -> {
                val order = payload.optJSONArray("order")
                val edit = PlaylistEdit.fromJson(if (order == null) payload else payload.put("tracks", JSONArray()))
                val tracks = if (order != null) {
                    require(operation == MusicToolOperation.SAVE_PLAYLIST)
                    val current = playlists.getAllLocalPlaylists().first().first { it.id == edit.id }
                    require(current.youtubePlaylistId == null && localPlaylistRevision(current.title, current.tracks.orEmpty(), null) == edit.revision) {
                        "This playlist changed on the watch. Refresh before saving."
                    }
                    applyPlaylistOrder(loadSongs(current.tracks.orEmpty()), order)
                } else {
                    require(edit.tracks.size <= 100) { "This playlist is too large for the old editor." }
                    edit.tracks.map { id ->
                        songs.getSongById(id).first() ?: catalog.resolveTracks(CatalogItem(CatalogKind.SONG, id, "Track")).single().toSongEntity()
                    }
                }
                playlists.saveEditablePlaylist(edit.id, edit.title, tracks, edit.revision, operation == MusicToolOperation.CREATE_PLAYLIST)
                catalog.clear(); OfflinePlaylists(context).requestRefresh()
                playlist(edit.id, payload)
            }
            MusicToolOperation.ADD_TO_PLAYLIST -> {
                val id = payload.getLong("id")
                val current = playlists.getAllLocalPlaylists().first().firstOrNull { it.id == id } ?: error("Playlist removed. Refresh your library.")
                require(current.youtubePlaylistId == null) { "Choose a local playlist." }
                val source = CatalogItem.fromJson(payload.getJSONObject("item"))
                val added = if (payload.has("sourceRevision")) {
                    val snapshot = catalog.previewCopy(source)
                    require(snapshot.revision == payload.getString("sourceRevision")) { "This playlist changed. Check its songs again." }
                    snapshot.tracks
                } else if (source.kind == CatalogKind.PLAYLIST && source.id != SHUFFLE_DOWNLOADS_ID) {
                    // Older companions cannot explain that only part of a playlist is available.
                    val snapshot = catalog.previewCopy(source)
                    require(!snapshot.partial) { "Update the companion to choose whether to copy the loaded songs." }
                    snapshot.tracks
                } else catalog.resolveTracks(source)
                val ids = current.tracks.orEmpty()
                require(ids.size + added.size <= MAX_EDIT_TRACKS) { "This playlist is too large. Choose a smaller selection." }
                val old = loadSongs(ids)
                playlists.saveEditablePlaylist(id, current.title, old + added.map { it.toSongEntity() }, payload.getString("revision"), false)
                catalog.clear(); OfflinePlaylists(context).requestRefresh(); JSONObject().put("added", added.size)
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

    private suspend fun loadSongs(ids: List<String>): List<com.maxrave.domain.data.entities.SongEntity> {
        val byId = ids.distinct().chunked(400).flatMap { songs.getSongsByListVideoId(it).first() }.associateBy { it.videoId }
        return ids.map { byId[it] ?: error("Playlist details are incomplete. Refresh before editing.") }
    }

    private suspend fun playlist(id: Long, payload: JSONObject): JSONObject {
        val p = playlists.getAllLocalPlaylists().first().firstOrNull { it.id == id } ?: error("Playlist removed. Refresh your library.")
        val ids = p.tracks.orEmpty()
        val revision = localPlaylistRevision(p.title, ids, p.youtubePlaylistId)
        val paged = payload.optBoolean("paged")
        val offset = if (paged) payload.optInt("offset") else 0
        require(offset in 0..ids.size && (offset == 0 || revision == payload.optString("revision"))) {
            "This playlist changed. Refresh before editing."
        }
        val slice = ids.subList(offset, minOf(offset + PLAYLIST_PAGE_SIZE, ids.size))
        val found = if (slice.isEmpty()) emptyMap() else songs.getSongsByListVideoId(slice).first().associateBy { it.videoId }
        val rows = JSONArray()
        for ((index, key) in slice.withIndex()) {
            val song = found[key]?.takeIf { it.title.isNotBlank() }?.toTrack() ?: continue
            rows.put(JSONObject().put("id", key).put("position", offset + index)
                .put("title", song.title.take(96)).put("subtitle", song.artists?.joinToString { it.name }.orEmpty().take(48)))
        }
        val notice = when {
            p.youtubePlaylistId != null -> "Linked YouTube playlists are read-only here."
            ids.size > MAX_EDIT_TRACKS -> "This playlist is too large to edit here."
            !paged && ids.size > PLAYLIST_PAGE_SIZE -> "Update the phone app to edit a large playlist."
            rows.length() != slice.size -> "Some tracks are missing. Refresh before editing."
            else -> ""
        }
        return JSONObject().put("id", id).put("title", p.title).put("revision", revision)
            .put("editable", notice.isEmpty()).put("notice", notice).put("tracks", rows)
            .put("paged", paged).put("total", ids.size).put("offset", offset).apply {
                if (paged && ids.size <= MAX_EDIT_TRACKS && offset + slice.size < ids.size) put("nextOffset", offset + slice.size)
            }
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
