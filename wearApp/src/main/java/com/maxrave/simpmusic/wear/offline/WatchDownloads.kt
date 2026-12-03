package com.maxrave.simpmusic.wear.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.StatFs
import com.maxrave.common.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.wearable.WatchCatalog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext

internal data class DownloadCollection(val id: String, val title: String, val revision: String, val originals: List<Track>,
    val tracks: List<Track>, val paused: Boolean, val limit: Int, val budget: Int, val replacements: Map<String, Track>)

/** Shared watch/companion download controls. Only compact public song metadata crosses the bridge. */
internal class WatchDownloads(context: Context) {
    private val context = context.applicationContext
    private val playlists = OfflinePlaylists(this.context)
    private val queue = OfflineQueue(this.context)
    private suspend fun handler(): DownloadHandler {
        (context as WearSimpMusicApplication).preparePlaybackCaches()
        return withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
    }
    suspend fun collections(): List<DownloadCollection> {
        val state = playlists.observe().first()
        return buildList {
        if (queue.sourceTracks().isNotEmpty()) add(DownloadCollection("queue", "Saved queue", queue.revision(), queue.sourceTracks(),
            queue.tracks(), queue.paused(), queue.trackLimit(), queue.budgetMb(), queue.replacements()))
        state.playlists.forEach { p -> add(DownloadCollection(p.id, p.title, p.revision,
            com.maxrave.common.offlineSelection(p.tracks, p.trackLimit), p.selectedTracks, p.paused, p.trackLimit,
            state.budgetMb, p.replacements)) }
    }
    }
    private suspend fun collection(payload: JSONObject): DownloadCollection {
        val target = collections().firstOrNull { it.id == payload.getString("id") } ?: error("This collection was removed. Refresh downloads.")
        require(payload.optString("revision") == target.revision) { "This collection changed. Refresh downloads." }
        return target
    }
    private fun Track.item(replaces: String = "") = CatalogItem(CatalogKind.SONG, videoId, title.take(160),
        artists?.joinToString { it.name }.orEmpty().take(160), thumbnails?.lastOrNull()?.url.orEmpty().take(256), replaces = replaces)

    suspend fun status(payload: JSONObject = JSONObject()): JSONObject {
        val downloads = handler(); val ready = downloads.completedAudioIds()
        val inventory = downloads.audioDownloadInventory().mapValues { (id, file) ->
            if (file.state == DownloadHandler.STATE_COMPLETED && id !in ready) file.copy(state = DownloadHandler.STATE_FAILED) else file
        }
        WatchOfflinePolicy.readyIds = ready
        val saved = collections()
        val fileIds = (inventory.keys + ready).sorted()
        val fileRevision = java.security.MessageDigest.getInstance("SHA-256")
            .digest(fileIds.joinToString("\n").toByteArray()).joinToString("") { "%02x".format(it) }
        val fileTracks = fileIds.map { id -> Track(album = null, artists = null, duration = null, durationSeconds = null,
            isAvailable = true, isExplicit = false, likeStatus = null, thumbnails = null, title = id, videoId = id,
            videoType = null, category = null, feedbackTokens = null, resultType = null, year = null) }
        val all = saved + listOf(DownloadCollection("files", "All download files", fileRevision, fileTracks, fileTracks, false, 0, 0, emptyMap()))
        val settings = playlists.observe().first(); val fs = StatFs(context.filesDir.absolutePath)
        val connection = context.getSystemService(ConnectivityManager::class.java)
        val network = connection?.getNetworkCapabilities(connection.activeNetwork)
        val connected = network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val unmetered = network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        val charging = context.getSystemService(BatteryManager::class.java)?.isCharging == true
        fun reason(p: DownloadCollection, progress: OfflineDownloadProgress): String = when {
            p.tracks.isEmpty() -> "No downloads yet"
            progress.ready == p.tracks.size -> "Ready to go"
            OfflineMode(context).enabled() -> "Offline mode · downloads paused"
            p.paused -> "Paused"
            fs.availableBytes < OfflineDispatch.FREE_RESERVE -> "Waiting for free storage"
            !connected -> "Waiting for a connection"
            playlists.chargingOnly() && !charging -> "Waiting for a charger"
            playlists.chargingOnly() && !unmetered -> "Waiting for unmetered Wi-Fi"
            progress.active > 0 -> "Downloading"
            progress.failed > 0 -> "Some recordings failed · Retry or choose another version"
            settings.message.startsWith("Auto-download budget") -> "Size budget reached · raise it or choose No limit"
            else -> "Waiting for Android to start downloads"
        }
        val rows = JSONArray()
        all.forEach { p ->
            val progress = offlineDownloadProgress(p.tracks.map { it.videoId }, ready, inventory)
            val files = p.tracks.map { it.videoId }.distinct().mapNotNull(inventory::get)
            rows.put(JSONObject().put("id", p.id).put("title", p.title.take(128)).put("revision", p.revision)
                .put("total", p.tracks.size).put("ready", progress.ready).put("active", progress.active)
                .put("failed", progress.failed).put("waiting", progress.waiting).put("paused", p.paused)
                .put("limit", p.limit).put("budgetMb", p.budget).put("bytes", files.sumOf { it.bytes })
                .put("expectedBytes", if (files.size == p.tracks.distinctBy { it.videoId }.size && files.all { it.contentLength > 0 }) files.sumOf { it.contentLength } else -1)
                .put("message", if (p.id == "files" && progress.waiting > 0 && progress.active == 0 && !OfflineMode(context).enabled()) "Includes individual files and saved collections" else reason(p, progress)).put("replacements", p.replacements.size).put("filesOnly", p.id == "files").put("canSetLimit", p.id != "files" && !p.id.startsWith("mix_")))
        }
        val result = JSONObject().put("collections", rows).put("offline", OfflineMode(context).enabled())
            .put("chargingOnly", playlists.chargingOnly()).put("quality", DownloadAudioQuality.fromWire(context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).getString(DownloadAudioQuality.KEY, null)).wire).put("budgetMb", settings.budgetMb).put("cleanup", settings.removeStale)
            .put("freeBytes", fs.availableBytes).put("totalBytes", fs.totalBytes)
            .put("cacheBytes", GlobalContext.get().get<CacheRepository>().getCacheSize(Config.DOWNLOAD_CACHE))
            .put("savedMusicBytes", inventory.filterKeys { it in ready }.values.sumOf { it.bytes.coerceAtLeast(0) })
        val id = payload.optString("id")
        if (id.isNotEmpty()) {
            val p = all.firstOrNull { it.id == id } ?: error("This collection was removed. Refresh downloads.")
            val offset = downloadPageOffset(payload.optInt("offset", 0), p.originals.size)
            val page = JSONArray()
            p.originals.drop(offset).take(20).forEach { source ->
                val original = if (p.id == "files") GlobalContext.get().get<SongRepository>().getSongById(source.videoId).first()?.toTrack() ?: source else source
                val track = p.replacements[original.videoId] ?: original; val file = inventory[track.videoId]
                page.put(JSONObject().put("original", original.item().toJson()).put("track", track.item().toJson())
                    .put("replaced", original.videoId in p.replacements).put("state", if (track.videoId in ready) DownloadHandler.STATE_COMPLETED else file?.state ?: -1)
                    .put("bytes", file?.bytes ?: 0).put("length", file?.contentLength ?: -1))
            }
            result.put("id", id).put("revision", p.revision).put("offset", offset).put("tracks", page)
                .put("nextOffset", if (offset + page.length() < p.originals.size) offset + page.length() else -1)
        }
        return result
    }

    suspend fun action(payload: JSONObject): JSONObject {
        when (payload.getString("action")) {
            "offline" -> OfflineMode(context).setEnabled(payload.getBoolean("enabled"))
            "policy" -> handler().setWatchDownloadPolicy(payload.getBoolean("chargingOnly"))
            "quality" -> {
                val quality = DownloadAudioQuality.entries.firstOrNull { it.wire == payload.getString("quality") }
                    ?: error("Choose Low, Standard or High download quality.")
                withContext(Dispatchers.IO) {
                    check(context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).edit()
                        .putString(DownloadAudioQuality.KEY, quality.wire).commit()) { "Couldn’t save download quality." }
                }
            }
            "queue_budget" -> { collection(payload).also { require(it.id == "queue") }; queue.configure(budgetMb = payload.getInt("budgetMb")) }
            "retry_file" -> {
                WatchOfflinePolicy.requireOnline()
                val id = payload.getString("videoId"); require(CatalogItem.validId(CatalogKind.SONG, id))
                val downloads = handler()
                val file = downloads.audioDownloadInventory()[id]
                require(file?.state == DownloadHandler.STATE_FAILED || (file?.state == DownloadHandler.STATE_COMPLETED && id !in downloads.completedAudioIds())) { "This file no longer needs retrying. Refresh downloads." }
                val track = GlobalContext.get().get<SongRepository>().getSongById(id).first()?.toTrack() ?: error("Track details are missing. Download this song again from search.")
                downloads.downloadTrack(id, track.title, track.thumbnails?.lastOrNull()?.url.orEmpty(), audioOnly = true)
            }
            "budget" -> playlists.settings(payload.getInt("budgetMb"), playlists.observe().first().removeStale)
            "cleanup" -> playlists.settings(playlists.observe().first().budgetMb, payload.getBoolean("enabled"))
            "pause_all" -> { if (queue.sourceTracks().isNotEmpty()) queue.pause(); collections().filter { it.id != "queue" }.forEach { playlists.pause(it.id) } }
            "retry_all" -> {
                WatchOfflinePolicy.requireOnline()
                if (queue.sourceTracks().isNotEmpty()) queue.retry(queue.chargingOnly())
                collections().filter { it.id != "queue" }.forEach { playlists.retry(it.id) }
            }
            "pause", "retry", "limit", "stop" -> {
                val p = collection(payload)
                when (payload.getString("action")) {
                    "pause" -> if (p.id == "queue") queue.pause() else playlists.pause(p.id)
                    "retry" -> { WatchOfflinePolicy.requireOnline(); if (p.id == "queue") queue.retry(queue.chargingOnly()) else playlists.retry(p.id) }
                    "limit" -> { require(!p.id.startsWith("mix_")) { "Change this mix’s length in Library → Offline mixes." }; val limit = payload.getInt("limit"); require(limit in offlineSongLimits); if (p.id == "queue") queue.configure(limit = limit) else playlists.setTrackLimit(p.id, limit) }
                    "stop" -> if (p.id == "queue") queue.clear() else if (p.id.startsWith("mix_")) {
                        val mix = OfflineMixes(context).list().firstOrNull { "mix_${it.id}" == p.id }
                        if (mix != null) OfflineMixes(context).remove(mix.id, mix.revision)
                    } else playlists.unpin(p.id)
                }
            }
            else -> error("Unknown download action")
        }
        return status(payload.takeIf { it.optString("action") in setOf("pause", "retry", "limit", "queue_budget") } ?: JSONObject())
    }

    suspend fun versions(payload: JSONObject): JSONObject {
        WatchOfflinePolicy.requireOnline()
        val p = collection(payload)
        val original = p.originals.firstOrNull { it.videoId == payload.getString("originalId") } ?: error("This track was removed.")
        val search = GlobalContext.get().get<SearchRepository>()
        val query = (original.title + " " + original.artists?.joinToString { it.name }.orEmpty()).take(200)
        val tracks = coroutineScope {
            val songs = async { withTimeoutOrNull(12_000) { search.getSearchDataSong(query).first() } }
            val videos = async { withTimeoutOrNull(12_000) { search.getSearchDataVideo(query).first() } }
            val a = songs.await(); val b = videos.await()
            check(a is Resource.Success || b is Resource.Success) { "Couldn’t find other recordings. Try again." }
            a?.data.orEmpty().map { it.toTrack() } + b?.data.orEmpty().map { it.toTrack() }
        }
        fun Track.candidate() = VersionCandidate(videoId, title, artists?.joinToString { it.name }.orEmpty(), durationSeconds)
        val byId = tracks.associateBy { it.videoId }
        return JSONObject().put("id", p.id).put("revision", p.revision).put("originalId", original.videoId)
            .put("versions", JSONArray().also { a -> matchingVersions(original.candidate(), tracks.map { it.candidate() }).filter { it.id != p.replacements[original.videoId]?.videoId }.take(20).forEach { match ->
                byId[match.id]?.let { a.put(it.item(original.videoId).copy(subtitle = listOfNotNull(it.artists?.joinToString { artist -> artist.name }, it.duration).joinToString(" · ")).toJson()) }
            } })
    }

    suspend fun replace(payload: JSONObject): JSONObject {
        WatchOfflinePolicy.requireOnline()
        val p = collection(payload)
        val original = p.originals.firstOrNull { it.videoId == payload.getString("originalId") } ?: error("This track was removed.")
        val replacement = payload.optJSONObject("item")?.let {
            val item = CatalogItem.fromJson(it); require(item.kind == CatalogKind.SONG && item.replaces == original.videoId)
            WatchCatalog(context).resolveTracks(item).single().also { track ->
                require(matchingVersions(VersionCandidate(original.videoId, original.title, original.artists?.joinToString { artist -> artist.name }.orEmpty(), original.durationSeconds),
                    listOf(VersionCandidate(track.videoId, track.title, track.artists?.joinToString { artist -> artist.name }.orEmpty(), track.durationSeconds))).isNotEmpty()) {
                    "This recording no longer matches. Search for another version again."
                }
                require(!track.isExplicit || GlobalContext.get().get<DataStoreManager>().explicitContentEnabled.first() != DataStoreManager.FALSE) { "Explicit content is disabled in watch settings." }
            }
        }
        if (p.id == "queue") queue.replaceRecording(original.videoId, replacement, p.revision)
        else playlists.replaceRecording(p.id, original.videoId, replacement, p.revision)
        return status(JSONObject().put("id", p.id))
    }
}
