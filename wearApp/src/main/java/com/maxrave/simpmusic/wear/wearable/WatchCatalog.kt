package com.maxrave.simpmusic.wear.wearable

import android.content.Context
import android.os.SystemClock
import com.maxrave.common.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.*
import com.maxrave.domain.utils.Resource
import com.maxrave.data.repository.findAlternativeRecordings
import com.maxrave.data.repository.alternativeRecordingReference
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.offline.OfflineQueue
import com.maxrave.simpmusic.wear.offline.OfflineLibrary
import com.maxrave.simpmusic.wear.ui.util.isOnline
import com.maxrave.simpmusic.wear.offline.OfflinePlaylists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

/** The companion browses the same catalogue/session as the watch, without a second extractor. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class WatchCatalog(private val context: Context) {
    private inline fun <reified T : Any> dependency(): T = GlobalContext.get().get()
    private data class Collection(
        val source: CatalogItem,
        val tracks: List<Track>,
        val complete: Boolean,
        // A playable offline selection may contain only part of the original list.
        val partialCopy: Boolean = !complete,
    )
    private val snapshots = CatalogSnapshots(SystemClock::elapsedRealtime)
    fun clear() { snapshots.clear() }

    suspend fun browse(node: String, request: CatalogRequest): CatalogPage {
        val readRevision = snapshots.revision()
        val store = dependency<com.maxrave.domain.manager.DataStoreManager>()
        val activeSession = store.catalogSession()
        val revision = snapshots.useSession(activeSession, readRevision)
        if (request.operation == CatalogOperation.PAGE) return snapshots.page(node, request.cursor, request.offset, revision)
        if (offlineOnly()) return offlinePage(node, request, revision)
        var source: CatalogItem? = null
        var notice = ""
        val title: String
        val items = when (request.operation) {
            CatalogOperation.HOME -> {
                title = "Made for your music"
                dependency<HomeRepository>().getHomeData(context).value().flatMap { section ->
                    section.contents.filterNotNull().mapNotNull { item ->
                        val (kind, id) = when {
                            !item.videoId.isNullOrBlank() -> CatalogKind.SONG to item.videoId!!
                            !item.playlistId.isNullOrBlank() -> CatalogKind.PLAYLIST to item.playlistId!!
                            item.browseId?.startsWith("UC") == true -> CatalogKind.ARTIST to item.browseId!!
                            item.browseId?.startsWith("MPRE") == true -> CatalogKind.ALBUM to item.browseId!!
                            item.browseId?.startsWith("VL") == true -> CatalogKind.PLAYLIST to item.browseId!!.removePrefix("VL")
                            else -> return@mapNotNull null
                        }
                        CatalogItem(kind, id, item.title, item.artists?.joinToString { it.name }.orEmpty(),
                            item.thumbnails.lastOrNull()?.url.orEmpty(), section.title)
                    }
                }
            }
            CatalogOperation.LIBRARY -> {
                title = "Your watch library"
                when (request.kind) {
                    CatalogKind.SONG -> dependency<SongRepository>().getLikedSongs().first().take(257).map { it.toTrack().item("Liked songs") }
                    CatalogKind.PLAYLIST -> dependency<LocalPlaylistRepository>().getAllLocalPlaylists().first().take(128).map {
                        CatalogItem(CatalogKind.PLAYLIST, "local_${it.id}", it.title, "${it.tracks.orEmpty().size} tracks", it.thumbnail.orEmpty(), "On your watch")
                    } + dependency<PlaylistRepository>().getLikedPlaylists().first().take(128).map {
                        CatalogItem(CatalogKind.PLAYLIST, it.id, it.title, it.author.orEmpty(), it.thumbnails, "Playlists")
                    }
                    CatalogKind.ALBUM -> dependency<AlbumRepository>().getLikedAlbums().first().take(257).map {
                        CatalogItem(CatalogKind.ALBUM, it.browseId, it.title, it.artistName.orEmpty().joinToString(), it.thumbnails.orEmpty(), "Albums")
                    }
                    CatalogKind.ARTIST -> dependency<ArtistRepository>().getFollowedArtists().first().take(257).map {
                        CatalogItem(CatalogKind.ARTIST, it.channelId, it.name, "Artist", it.thumbnails.orEmpty(), "Followed artists")
                    }
                }
            }
            CatalogOperation.SEARCH -> {
                title = request.query
                val repository = dependency<SearchRepository>()
                when (request.kind) {
                    CatalogKind.SONG -> repository.getSearchDataSong(request.query).value().map {
                        CatalogItem(CatalogKind.SONG, it.videoId, it.title.orEmpty(), it.artists?.joinToString { artist -> artist.name }.orEmpty(), it.thumbnails?.lastOrNull()?.url.orEmpty())
                    }
                    CatalogKind.ALBUM -> repository.getSearchDataAlbum(request.query).value().map {
                        CatalogItem(CatalogKind.ALBUM, it.browseId, it.title, it.artists.joinToString { artist -> artist.name }, it.thumbnails.lastOrNull()?.url.orEmpty())
                    }
                    CatalogKind.ARTIST -> repository.getSearchDataArtist(request.query).value().map {
                        CatalogItem(CatalogKind.ARTIST, it.browseId, it.artist, "Artist", it.thumbnails.lastOrNull()?.url.orEmpty())
                    }
                    CatalogKind.PLAYLIST -> {
                        val responses = coroutineScope {
                            val direct = async { withTimeoutOrNull(15_000) { repository.getSearchDataPlaylist(request.query).first() } }
                            val featured = async { withTimeoutOrNull(15_000) { repository.getSearchDataFeaturedPlaylist(request.query).first() } }
                            listOf(direct.await(), featured.await())
                        }
                        require(responses.any { it is Resource.Success }) { "The watch couldn’t load this music. Check its connection and try again." }
                        if (responses.any { it !is Resource.Success }) notice = "Some playlist results couldn’t load. Refresh to try again."
                        responses.filter { it is Resource.Success }.flatMap { it?.data.orEmpty() }.distinctBy { it.browseId }.map {
                            CatalogItem(CatalogKind.PLAYLIST, it.browseId.removePrefix("VL"), it.title, it.author, it.thumbnails.lastOrNull()?.url.orEmpty())
                        }
                    }
                }
            }
            CatalogOperation.ALTERNATIVES -> {
                val requested = checkNotNull(request.item)
                val queuedTracks = withContext(Dispatchers.Main.immediate) {
                    (context.applicationContext as WearSimpMusicApplication).playbackHandler
                        ?.queueData?.value?.data?.listTracks.orEmpty().toList()
                }
                val original = alternativeRecordingReference(requested, queuedTracks) { id ->
                    dependency<SongRepository>().getSongById(id).firstOrNull()?.toTrack()
                }
                title = "Find another version"
                source = original.source
                notice = "Choose a recording, then use it in place of the current track. Other queued music stays in place."
                val search = dependency<SearchRepository>()
                val query = original.query
                val searched = findAlternativeRecordings(search, query, "Couldn’t search for another version. Check the watch’s connection and try again.")
                val tracks = searched.tracks
                if (searched.partial) notice += " Some results couldn’t load. Search again to retry."
                fun Track.candidate() = VersionCandidate(videoId, this.title, artists?.joinToString { it.name }.orEmpty(), durationSeconds)
                val byId = tracks.associateBy { it.videoId }
                matchingVersions(original.candidate, tracks.map { it.candidate() }).mapNotNull { match ->
                    byId[match.id]?.let { track -> track.item().copy(
                        subtitle = listOfNotNull(track.artists?.joinToString { it.name }, track.duration).joinToString(" · "),
                        replaces = original.source.id)
                    }
                }
            }
            CatalogOperation.OPEN -> {
                val target = checkNotNull(request.item)
                if (target.kind == CatalogKind.ARTIST) {
                    val artist = dependency<ArtistRepository>().getArtistData(target.id).value()
                    title = artist.name
                    source = target.copy(title = title, artwork = artist.thumbnails?.lastOrNull()?.url.orEmpty())
                    artist.songs?.results.orEmpty().map {
                        CatalogItem(CatalogKind.SONG, it.videoId, it.title, it.artists?.joinToString { artist -> artist.name }.orEmpty(), it.thumbnails.lastOrNull()?.url.orEmpty(), "Songs")
                    } + artist.albums?.results.orEmpty().map {
                        CatalogItem(CatalogKind.ALBUM, it.browseId, it.title, it.year, it.thumbnails.lastOrNull()?.url.orEmpty(), "Albums")
                    } + artist.singles?.results.orEmpty().map {
                        CatalogItem(CatalogKind.ALBUM, it.browseId, it.title, it.year, it.thumbnails.lastOrNull()?.url.orEmpty(), "Singles")
                    }
                } else {
                    val collection = resolve(target)
                    source = collection.source.copy(replaces = target.replaces)
                    title = collection.source.title
                    if (!collection.complete) notice = if (collection.source.kind == CatalogKind.PLAYLIST)
                        "The full playlist couldn’t be confirmed. Add to playlist shows which songs you can copy."
                    else "Some details are missing. Choose an individual song."
                    collection.tracks.map { it.item() }
                }
            }
            CatalogOperation.PAGE -> error("Handled above")
        }.filter { it.title.isNotBlank() && CatalogItem.validId(it.kind, it.id) }
        if (store.catalogSession() != activeSession) {
            snapshots.clear()
            error("Your music session changed. Refresh these results.")
        }
        return snapshots.store(node, title, items, source, notice, revision)
    }

    private fun offlineOnly() = WatchOfflinePolicy.enabled || !context.isOnline()

    private suspend fun savedCollection(item: CatalogItem) = when (item.kind) {
        CatalogKind.ALBUM -> OfflinePlaylists(context).collection("album_" + item.id)
        CatalogKind.PLAYLIST -> OfflinePlaylists(context).forShortcut(item.id)
        else -> null
    }

    private suspend fun playbackHandler(): MediaPlayerHandler {
        (context.applicationContext as WearSimpMusicApplication).preparePlaybackCaches()
        com.maxrave.media3.service.PlaybackServiceConnection.get(context).ensureConnected()
        return withContext(Dispatchers.Main.immediate) { dependency<MediaPlayerHandler>() }
    }

    data class CopySource(val tracks: List<Track>, val partial: Boolean) {
        val revision = localPlaylistRevision(if (partial) "loaded" else "complete", tracks.map { it.videoId }, null)
    }

    suspend fun previewCopy(item: CatalogItem): CopySource {
        require(item.kind == CatalogKind.PLAYLIST)
        val saved = when {
            item.id == SHUFFLE_DOWNLOADS_ID || item.id == "queue" -> null
            item.id.startsWith("local_") || item.id.startsWith("mix_") -> null
            else -> OfflinePlaylists(context).forShortcut(item.id)
        }
        val source = if (saved != null && (saved.partial || offlineOnly())) {
            CopySource(saved.selectedTracks, saved.partial || saved.selectedTracks.size < saved.tracks.size)
        } else {
            val resolved = resolve(item)
            CopySource(resolved.tracks, resolved.partialCopy)
        }
        require(source.tracks.isNotEmpty() && source.tracks.all { it.title.isNotBlank() && CatalogItem.validId(CatalogKind.SONG, it.videoId) }) {
            "Playlist details are missing. Retry the playlist on the watch."
        }
        return source
    }

    suspend fun command(item: CatalogItem, command: CatalogCommand): String {
        if (item.kind == CatalogKind.PLAYLIST && command == CatalogCommand.DOWNLOAD) {
            require(item.id != SHUFFLE_DOWNLOADS_ID && item.id != "queue") { "This collection already uses saved music." }
        }
        if (command == CatalogCommand.PLAY) {
            // Tile and companion actions must resolve the same saved selection. Don't ask
            // YouTube to reconstruct the playlist before trying files already on the watch.
            when {
                item.id == SHUFFLE_DOWNLOADS_ID -> {
                    OfflineLibrary(context).play(playbackHandler(), shuffle = true)
                    return "Shuffling downloaded music"
                }
                item.kind == CatalogKind.PLAYLIST && item.id == "queue" -> {
                    OfflineQueue(context).play(playbackHandler())
                    return "Playing the saved queue"
                }
                item.kind == CatalogKind.PLAYLIST && item.id.startsWith("mix_") -> {
                    OfflinePlaylists(context).play(item.id, playbackHandler())
                    return "Playing the offline mix"
                }
                else -> {
                    val saved = savedCollection(item)
                    if (saved != null && OfflinePlaylists(context).playReady(saved.id, playbackHandler())) {
                        return "Playing saved tracks on your watch"
                    }
                }
            }
        }
        if (WatchOfflinePolicy.enabled && command == CatalogCommand.DOWNLOAD) WatchOfflinePolicy.requireOnline()
        require(item.kind != CatalogKind.ARTIST) { "Choose a song, album or playlist." }
        if (command == CatalogCommand.DOWNLOAD && item.id.startsWith("mix_")) {
            com.maxrave.simpmusic.wear.offline.OfflineMixes(context).requestRefresh(item.id.removePrefix("mix_"))
            return "Mix refresh requested. It prepares on Wi-Fi while charging."
        }
        val collection = resolve(item)
        val tracks = collection.tracks.map { track -> track.copy(thumbnails = track.thumbnails?.takeIf { it.isNotEmpty() }) }
        require(collection.complete && tracks.isNotEmpty() && tracks.all { it.title.isNotBlank() && CatalogItem.validId(CatalogKind.SONG, it.videoId) }) {
            "Complete track details are unavailable. Choose an individual track or try again."
        }
        if (command == CatalogCommand.USE_VERSION) {
            require(!tracks.single().isExplicit || dependency<com.maxrave.domain.manager.DataStoreManager>().explicitContentEnabled.first() !=
                com.maxrave.domain.manager.DataStoreManager.FALSE) { "Explicit content is disabled in your watch settings." }
        }
        (context.applicationContext as WearSimpMusicApplication).preparePlaybackCaches()
        if (command == CatalogCommand.DOWNLOAD) {
            if (item.kind == CatalogKind.PLAYLIST) {
                OfflinePlaylists(context).pin(item.id.removePrefix("VL"), collection.source.title, tracks)
            } else if (item.kind == CatalogKind.ALBUM) {
                OfflinePlaylists(context).pin("album_${item.id}", collection.source.title, tracks)
            } else {
                val songs = dependency<SongRepository>()
                val downloads = withContext(Dispatchers.Main.immediate) { dependency<DownloadHandler>() }
                for (track in tracks.distinctBy { it.videoId }) {
                    if (songs.getSongById(track.videoId).first() == null) songs.insertSong(track.toSongEntity()).first()
                    downloads.downloadTrack(track.videoId, track.title, track.thumbnails?.lastOrNull()?.url.orEmpty(), audioOnly = true)
                }
            }
            return "Added to watch downloads. The watch’s Wi-Fi and charging settings apply."
        }
        withContext(Dispatchers.Main.immediate) {
            val handler = dependency<MediaPlayerHandler>()
            com.maxrave.media3.service.PlaybackServiceConnection.get(context).ensureConnected()
            if (command == CatalogCommand.USE_VERSION) {
                require(item.replaces.isNotBlank() && tracks.size == 1) { "Choose a replacement recording." }
                val queue = handler.queueData.value?.data ?: error("The queue changed. Find another version again.")
                val index = handler.player.currentMediaItemIndex
                require(index in queue.listTracks.indices && queue.listTracks[index].videoId == item.replaces &&
                    handler.player.currentMediaItem?.mediaId?.removePrefix(MERGING_DATA_TYPE.VIDEO) == item.replaces) {
                    "The track changed. Find another version for the current song."
                }
                val updated = queue.listTracks.toMutableList().also { it[index] = tracks.single() }
                handler.resetSongAndQueue()
                handler.setQueueData(queue.copy(listTracks = updated, firstPlayedTrack = tracks.single()))
                handler.loadMediaItem(tracks.single(), Config.PLAYLIST_CLICK, index)
            } else if (command == CatalogCommand.QUEUE) {
                require(handler.loadMoreCatalog(ArrayList(tracks), isAddToQueue = true)) { "This queue cannot be edited. Check the watch’s radio/endless queue settings." }
                if (handler.player.playbackState == androidx.media3.common.Player.STATE_IDLE) handler.player.prepare()
            } else {
                handler.resetSongAndQueue()
                val queueId = if (item.id.startsWith("mix_")) "wear_offline_mix:${item.id}" else item.id
                handler.setQueueData(QueueData.Data(tracks, tracks.first(), queueId, collection.source.title, PlaylistType.PLAYLIST))
                handler.loadMediaItem(tracks.first(), Config.PLAYLIST_CLICK, 0)
            }
        }
        return if (command == CatalogCommand.QUEUE) "Added to the watch queue." else "Playback requested on your watch."
    }

    internal suspend fun resolveTracks(item: CatalogItem): List<Track> {
        val collection = resolve(item)
        require(collection.complete && collection.tracks.isNotEmpty()) { "Choose a complete collection." }
        return collection.tracks
    }

    private suspend fun resolve(item: CatalogItem): Collection {
        if (item.id == SHUFFLE_DOWNLOADS_ID) {
            val tracks = com.maxrave.simpmusic.wear.offline.OfflineLibrary(context).tracks()
            return Collection(CatalogItem(CatalogKind.PLAYLIST, SHUFFLE_DOWNLOADS_ID, "Shuffle downloads", "All downloaded music"), tracks, true)
        }
        // The saved queue stays local even if the watch reconnects between preview and confirmation.
        if ((item.kind == CatalogKind.PLAYLIST && item.id == "queue") || offlineOnly()) {
            val all = OfflineLibrary(context).tracks()
            var partialCopy = false
            val verified = all.mapTo(hashSetOf()) { it.videoId }
            val selected = when (item.kind) {
                CatalogKind.SONG -> all.filter { it.videoId == item.id }
                CatalogKind.ALBUM -> savedCollection(item)?.selectedTracks?.filter { it.videoId in verified }
                    ?: all.filter { it.album?.id == item.id }
                CatalogKind.ARTIST -> all.filter { t -> t.artists.orEmpty().any { it.id == item.id || it.name == item.title } }
                CatalogKind.PLAYLIST -> {
                    val stored = when {
                        item.id == "queue" -> OfflineQueue(context).tracks()
                        item.id.startsWith("mix_") -> com.maxrave.simpmusic.wear.offline.OfflineMixes(context)
                            .readyTracks(item.id.removePrefix("mix_"))
                        else -> savedCollection(item)?.selectedTracks
                    }
                    val local = if (stored == null && item.id.startsWith("local_")) {
                        val id = item.id.removePrefix("local_").toLongOrNull() ?: error("Invalid local playlist.")
                        dependency<LocalPlaylistRepository>().getFullPlaylistTracks(id).map { it.toTrack() }
                    } else emptyList()
                    val entries = stored ?: local
                    val available = entries.filter { it.videoId in verified }
                    partialCopy = available.size != entries.size
                    available
                }
            }
            require(selected.isNotEmpty()) { "This music is not downloaded. Choose saved music or turn off offline mode." }
            return Collection(item, selected, complete = true, partialCopy = partialCopy)
        }
        return when (item.kind) {
        CatalogKind.SONG -> {
            val songs = dependency<SongRepository>()
            val track = songs.getSongById(item.id).first()?.takeIf { it.title.isNotBlank() }?.toTrack()
                ?: songs.getTrackMetadata(item.id).value()
            Collection(track.item(), listOf(track), true)
        }
        CatalogKind.PLAYLIST -> {
            if (item.id.startsWith("mix_")) {
                val tracks = com.maxrave.simpmusic.wear.offline.OfflineMixes(context).readyTracks(item.id.removePrefix("mix_"))
                return Collection(item, tracks, true)
            }
            if (item.id.startsWith("local_")) {
                val id = item.id.removePrefix("local_").toLongOrNull() ?: error("Invalid local playlist.")
                val repository = dependency<LocalPlaylistRepository>()
                val playlist = repository.getAllLocalPlaylists().first().firstOrNull { it.id == id } ?: error("This playlist no longer exists.")
                val tracks = repository.getFullPlaylistTracks(id).map { it.toTrack() }
                return Collection(item.copy(title = playlist.title), tracks, tracks.size == playlist.tracks.orEmpty().size)
            }
            val playlist = dependency<PlaylistRepository>().getFullPlaylistData(item.id.removePrefix("VL")).value()
            Collection(item.copy(title = playlist.title, artwork = playlist.thumbnails.lastOrNull()?.url.orEmpty()), playlist.tracks, playlist.isComplete)
        }
        CatalogKind.ALBUM -> {
            val album = dependency<AlbumRepository>().getAlbumData(item.id).value()
            Collection(item.copy(title = album.title, subtitle = album.artists.joinToString { it.name }, artwork = album.thumbnails?.lastOrNull()?.url.orEmpty()),
                album.tracks, album.trackCount == album.tracks.size)
        }
        CatalogKind.ARTIST -> error("Choose an artist’s album or song.")
    } }

    private suspend fun offlinePage(node: String, request: CatalogRequest, revision: Long): CatalogPage {
        val tracks = OfflineLibrary(context).tracks()
        val verified = tracks.mapTo(hashSetOf()) { it.videoId }
        require(request.operation != CatalogOperation.ALTERNATIVES) { "Turn off offline mode to find other recordings." }
        val items = if (request.operation == CatalogOperation.OPEN) resolve(checkNotNull(request.item)).tracks.map { it.item() }
        else when (request.kind) {
            CatalogKind.SONG -> tracks.map { it.item("Downloaded") }
            CatalogKind.ALBUM -> tracks.mapNotNull { it.album }.distinctBy { it.id }.map { CatalogItem(CatalogKind.ALBUM, it.id, it.name, "Downloaded album") }
            CatalogKind.ARTIST -> tracks.flatMap { it.artists.orEmpty() }.distinctBy { it.id ?: it.name }.map { CatalogItem(CatalogKind.ARTIST, it.id ?: "offline_" + bridgeDigest(it.name).take(16), it.name, "Downloaded artist") }
            CatalogKind.PLAYLIST -> com.maxrave.simpmusic.wear.offline.WatchDownloads(context).collections().map { p ->
                CatalogItem(CatalogKind.PLAYLIST, p.id, p.title, "${p.tracks.count { it.videoId in verified }} downloaded")
            } + CatalogItem(CatalogKind.PLAYLIST, SHUFFLE_DOWNLOADS_ID, "Shuffle downloads", "All downloaded music")
        }
        val filtered = items.filter { request.query.isBlank() || (it.title + " " + it.subtitle).contains(request.query, true) }
        return snapshots.store(node, "On your watch", filtered, request.item, "Offline mode · downloaded music only", revision)
    }

    private fun Track.item(section: String = "") = CatalogItem(CatalogKind.SONG, videoId, title,
        artists?.joinToString { it.name }.orEmpty(), thumbnails?.lastOrNull()?.url.orEmpty(), section)

    private suspend fun com.maxrave.domain.manager.DataStoreManager.catalogSession(): String =
        bridgeDigest(loggedIn.first() + ":" + pageId.first() + ":" + cookie.first() + ":" + WatchOfflinePolicy.enabled)

    private suspend fun <T> Flow<Resource<T>>.value(): T {
        val result = firstOrNull()
        require(result is Resource.Success && result.data != null) { "The watch couldn’t load this music. Check its connection and try again." }
        return checkNotNull(result.data)
    }
}
