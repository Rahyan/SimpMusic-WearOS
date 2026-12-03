package com.maxrave.simpmusic.companion.playback

import android.content.Context
import android.os.SystemClock
import com.maxrave.common.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.*
import com.maxrave.domain.repository.*
import com.maxrave.domain.utils.Resource
import com.maxrave.data.repository.findAlternativeRecordings
import com.maxrave.data.repository.alternativeRecordingReference
import com.maxrave.domain.utils.toTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.core.context.GlobalContext

/** Uses the shared repositories and the phone's own session; a watch is not required. */
internal class PhoneCatalog(private val context: Context, private val runtime: PhonePlaybackRuntime) {
    private inline fun <reified T : Any> dependency(): T = GlobalContext.get().get()
    private data class Collection(val source: CatalogItem, val tracks: List<Track>, val complete: Boolean)
    private val snapshots = CatalogSnapshots(SystemClock::elapsedRealtime)
    fun clear() { snapshots.clear() }

    suspend fun browse(request: CatalogRequest): CatalogPage {
        val node = "phone"
        val readRevision = snapshots.revision()
        val store = dependency<com.maxrave.domain.manager.DataStoreManager>()
        val activeSession = store.catalogSession()
        val revision = snapshots.useSession(activeSession, readRevision)
        if (request.operation == CatalogOperation.PAGE) return snapshots.page(node, request.cursor, request.offset, revision)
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
                title = "Your phone library"
                when (request.kind) {
                    CatalogKind.SONG -> dependency<SongRepository>().getLikedSongs().first().take(257).map { it.toTrack().item("Liked songs") }
                    CatalogKind.PLAYLIST -> dependency<LocalPlaylistRepository>().getAllLocalPlaylists().first().take(128).map {
                        CatalogItem(CatalogKind.PLAYLIST, "local_${it.id}", it.title, "${it.tracks.orEmpty().size} tracks", it.thumbnail.orEmpty(), "On your phone")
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
                        require(responses.any { it is Resource.Success }) { "The phone couldn’t load this music. Check your connection and try again." }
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
                    dependency<MediaPlayerHandler>().queueData.value?.data?.listTracks.orEmpty().toList()
                }
                val original = alternativeRecordingReference(requested, queuedTracks) { id ->
                    dependency<SongRepository>().getSongById(id).firstOrNull()?.toTrack()
                }
                title = "Find another version"
                source = original.source
                notice = "Choose a recording, then use it in place of the current track. Other queued music stays in place."
                val search = dependency<SearchRepository>()
                val query = original.query
                val searched = findAlternativeRecordings(search, query, "Couldn’t search for another version. Check your phone’s connection and try again.")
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
                    if (!collection.complete) notice = "Some playlist details are missing. Individual tracks are available; collection actions need complete details."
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

    suspend fun command(item: CatalogItem, command: CatalogCommand): String {
        require(command != CatalogCommand.DOWNLOAD) { "Offline downloads are managed on your watch." }
        require(item.kind != CatalogKind.ARTIST) { "Choose an artist’s song or album." }
        val collection = resolve(item)
        require(collection.complete && collection.tracks.isNotEmpty()) { "Complete track details are unavailable. Choose an individual song or try again." }
        withContext(Dispatchers.Main.immediate) {
            if (command != CatalogCommand.QUEUE) {
                val selected = collection.tracks.first()
                require(!WatchOfflinePolicy.enabled || selected.videoId in WatchOfflinePolicy.readyIds) {
                    "This track is not available offline."
                }
                require(!selected.isExplicit || dependency<com.maxrave.domain.manager.DataStoreManager>().explicitContentEnabled.first() !=
                    com.maxrave.domain.manager.DataStoreManager.FALSE) {
                    "Explicit recordings are disabled on your phone. Change this in Phone playback settings."
                }
            }
            runtime.connect()
            val handler = dependency<MediaPlayerHandler>()
            val tracks = collection.tracks
            when (command) {
                CatalogCommand.QUEUE -> check(handler.loadMoreCatalog(ArrayList(tracks), isAddToQueue = true)) { "This queue cannot be edited yet. Try again." }
                CatalogCommand.USE_VERSION -> {
                    val queue = handler.queueData.value?.data ?: error("The queue changed.")
                    val index = handler.player.currentMediaItemIndex
                    require(index in queue.listTracks.indices && queue.listTracks[index].videoId == item.replaces && tracks.size == 1) { "The current track changed. Search for another recording again." }
                    val updated = queue.listTracks.toMutableList().also { it[index] = tracks.single() }
                    handler.setQueueData(queue.copy(listTracks = updated, firstPlayedTrack = tracks.single()))
                    handler.loadMediaItem(tracks.single(), Config.PLAYLIST_CLICK, index)
                }
                else -> {
                    // Replace the queue without an empty player/notification between recordings.
                    handler.setQueueData(QueueData.Data(tracks, tracks.first(), item.id, collection.source.title, PlaylistType.PLAYLIST))
                    handler.loadMediaItem(tracks.first(), Config.PLAYLIST_CLICK, 0)
                }
            }
        }
        return if (command == CatalogCommand.QUEUE) "Added to the phone queue." else "Playback requested on your phone."
    }

    private suspend fun resolve(item: CatalogItem): Collection {
        return when (item.kind) {
        CatalogKind.SONG -> {
            val songs = dependency<SongRepository>()
            val track = songs.getSongById(item.id).first()?.takeIf { it.title.isNotBlank() }?.toTrack()
                ?: songs.getTrackMetadata(item.id).value()
            Collection(track.item(), listOf(track), true)
        }
        CatalogKind.PLAYLIST -> {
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

    private fun Track.item(section: String = "") = CatalogItem(CatalogKind.SONG, videoId, title,
        artists?.joinToString { it.name }.orEmpty(), thumbnails?.lastOrNull()?.url.orEmpty(), section)

    private suspend fun com.maxrave.domain.manager.DataStoreManager.catalogSession(): String =
        bridgeDigest(loggedIn.first() + ":" + pageId.first() + ":" + cookie.first())

    private suspend fun <T> Flow<Resource<T>>.value(): T {
        val result = firstOrNull()
        require(result is Resource.Success && result.data != null) { "The phone couldn’t load this music. Check your connection and try again." }
        return checkNotNull(result.data)
    }
}
