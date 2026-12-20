package com.maxrave.simpmusic.wear.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.common.Config
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.home.Content
import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.simpmusic.wear.ui.components.PlaybackControlIcon
import com.maxrave.simpmusic.wear.ui.components.QuickAction
import com.maxrave.simpmusic.wear.ui.components.QuickActions
import com.maxrave.simpmusic.wear.ui.components.WearEmptyState
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearErrorState
import com.maxrave.simpmusic.wear.ui.components.WearLoadingState
import com.maxrave.simpmusic.wear.ui.util.friendlyNetworkError
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import org.koin.core.context.GlobalContext

private const val LOADING = "__loading__"

@Composable
fun DiscoverScreen(
    mediaPlayerHandler: MediaPlayerHandler,
    openSearch: () -> Unit,
    openPlaylistsDirectory: () -> Unit,
    openDownloads: () -> Unit,
    openNowPlaying: () -> Unit,
    openQueue: () -> Unit,
    openLibrary: () -> Unit,
    openAccounts: () -> Unit,
    openYtPlaylist: (String) -> Unit,
    openAlbum: (String) -> Unit,
    openArtist: (String) -> Unit,
    offlineBrowsing: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val dataStoreManager: DataStoreManager = remember { GlobalContext.get().get() }
    val homeRepository: HomeRepository = remember { GlobalContext.get().get() }
    val phoneView by remember { dataStoreManager.getString(com.maxrave.common.WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).map { it ?: DataStoreManager.FALSE } }
        .collectAsStateWithLifecycle(initialValue = null)
    var refreshNonce by remember { mutableIntStateOf(0) }
    var selectedTrack by remember { mutableStateOf<Track?>(null) }
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    androidx.compose.runtime.LaunchedEffect(offlineBrowsing) { listState.scrollToItem(0) }
    val loggedIn = dataStoreManager.loggedIn.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value == DataStoreManager.TRUE
    val pageId = dataStoreManager.pageId.collectAsStateWithLifecycle(initialValue = "").value
    val sessionKey = if (loggedIn) pageId else "guest"
    val saved = rememberSavedMusic(offlineBrowsing && selectedTrack == null)

    val homeRes by
        remember(refreshNonce, sessionKey, offlineBrowsing) {
            if (offlineBrowsing) kotlinx.coroutines.flow.flowOf(Resource.Success<List<HomeItem>>(emptyList())) else homeRepository.getHomeData(context)
        }
            .collectAsStateWithLifecycle(initialValue = Resource.Error(LOADING))
    val control = mediaPlayerHandler.controlState.collectAsStateWithLifecycle().value
    val simpleState = mediaPlayerHandler.simpleMediaState.collectAsStateWithLifecycle().value
    val isMiniLoading =
        when (simpleState) {
            is SimpleMediaState.Loading -> control.isPlaying || simpleState.duration <= 0L
            is SimpleMediaState.Buffering -> control.isPlaying
            else -> false
        }
    val nowPlayingState = mediaPlayerHandler.nowPlayingState.collectAsStateWithLifecycle().value

    val trackForDetails = selectedTrack
    if (trackForDetails != null) {
        SongDetailsScreen(
            track = trackForDetails,
            mediaPlayerHandler = mediaPlayerHandler,
            onBack = { selectedTrack = null },
            onPlayRequested = {
                mediaPlayerHandler.loadMediaItem(
                    anyTrack = trackForDetails,
                    type = Config.SONG_CLICK,
                    index = null,
                )
            },
            onOpenNowPlaying = openNowPlaying,
            onOpenArtist = if (offlineBrowsing) null else ({ artistId -> openArtist(artistId) }),
        )
        return
    }

    val screen = LocalConfiguration.current
    val compactHeader = screen.screenHeightDp < 215 || screen.fontScale > 1.1f
    val subtitle = when {
        offlineBrowsing -> "Saved on your watch"
        compactHeader -> null
        loggedIn -> "Made for your music"
        else -> "Explore as a guest"
    }
    WearList(state = listState, contentPadding = PaddingValues(
        start = 16.dp, end = 16.dp, top = if (compactHeader) 25.dp else 30.dp, bottom = 46.dp,
    )) {
        item {
            com.maxrave.simpmusic.wear.ui.components.WearScreenHeader("Discover", subtitle)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                IconButton(onClick = openSearch, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Search, "Search music") }
                IconButton(onClick = { scope.launch {
                    try {
                        (context.applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication).phonePlayer.setPhoneView(true)
                        openNowPlaying()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Toast.makeText(context, "Couldn’t open phone controls. Try again.", Toast.LENGTH_SHORT).show() }
                } }, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Smartphone, "Open phone player") }
                IconButton(onClick = openAccounts, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.AccountCircle, "Account and settings") }
            }
        }

        item {
            QuickActions(
                QuickAction("Playlists", Icons.AutoMirrored.Filled.QueueMusic, openPlaylistsDirectory),
                QuickAction("Downloads", Icons.Filled.Download, openDownloads),
            )
        }

        if (phoneView == DataStoreManager.FALSE && nowPlayingState.isNotEmpty()) item {
            MiniPlayerHeader(
                title =
                    nowPlayingState.songEntity?.title
                        ?: nowPlayingState.track?.title
                        ?: nowPlayingState.mediaItem.metadata.title
                        ?: "Nothing playing",
                artist =
                    nowPlayingState.songEntity?.artistName?.joinToString()
                        ?: nowPlayingState.track?.artists?.joinToString { it.name }
                        ?: nowPlayingState.mediaItem.metadata.artist
                        ?: "",
                isPlaying = control.isPlaying,
                isLoading = isMiniLoading,
                hasNext = control.isNextAvailable,
                hasPrev = control.isPreviousAvailable,
                onPrev = { scope.launch { mediaPlayerHandler.onPlayerEvent(PlayerEvent.Previous) } },
                onPlayPause = { scope.launch { mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause) } },
                onNext = { scope.launch { mediaPlayerHandler.onPlayerEvent(PlayerEvent.Next) } },
                onOpenNowPlaying = openNowPlaying,
                onOpenQueue = openQueue,
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Library",
                    style = MaterialTheme.typography.labelLarge,
                    modifier =
                        Modifier
                            .clickable(onClick = openLibrary)
                            .padding(vertical = 6.dp),
                )
                IconButton(
                    onClick = {
                        refreshNonce++
                        Toast.makeText(context, "Refreshing...", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                }
            }
        }

        if (offlineBrowsing) {
            if (saved.loading) item { WearLoadingState("Loading downloads…") }
            if (saved.error.isNotBlank()) item { Text(saved.error) }
            if (!saved.loading && saved.tracks.isEmpty()) item {
                WearEmptyState("No downloaded music yet.", "Download songs when you’re online. Your player and settings are still available.")
            }
            if (saved.tracks.isNotEmpty()) {
                item { FilledTonalButton(onClick = { scope.launch {
                    try { com.maxrave.simpmusic.wear.offline.OfflineLibrary(context).play(mediaPlayerHandler, saved.tracks, true); openNowPlaying() }
                    catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; Toast.makeText(context, "Couldn’t play these downloads.", Toast.LENGTH_SHORT).show() }
                } }, modifier = Modifier.fillMaxWidth()) { Text("Shuffle downloads") } }
                item { Text("Downloaded music", style = MaterialTheme.typography.titleSmall) }
                items(saved.tracks.take(8).size) { index -> val track = saved.tracks[index]
                    FilledTonalButton(onClick = { selectedTrack = track }, modifier = Modifier.fillMaxWidth()) {
                        Column { Text(track.title, maxLines = 2); Text(track.artists?.joinToString { it.name }.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                    }
                }
                item { FilledTonalButton(onClick = openLibrary, modifier = Modifier.fillMaxWidth()) { Text("Open library") } }
            }
            return@WearList
        }
        when (homeRes) {
            is Resource.Success -> {
                val items = (homeRes as Resource.Success<List<HomeItem>>).data.orEmpty()
                if (items.isEmpty()) {
                    item {
                        Spacer(Modifier.height(12.dp))
                        WearEmptyState(
                            title = "No recommendations available.",
                            hint = "Tap refresh or check Accounts sign-in.",
                        )
                    }
                } else {
                    items.forEach { section ->
                        val sectionTitle = section.title
                        item {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = section.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!section.subtitle.isNullOrBlank()) {
                                Text(
                                    text = section.subtitle.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        val contents =
                            section.contents
                                .filterNotNull()
                                .take(6)

                        contents.forEach { content ->
                            item {
                                ContentRow(
                                    content = content,
                                    onClick = {
                                        when {
                                            !content.videoId.isNullOrBlank() -> {
                                                selectedTrack = content.toTrack()
                                            }
                                            !content.playlistId.isNullOrBlank() -> {
                                                val playlistId = content.playlistId!!
                                                when (
                                                    resolveDiscoverBrowseTarget(
                                                        id = playlistId,
                                                        sectionTitle = sectionTitle,
                                                        defaultTarget = DiscoverBrowseTarget.PLAYLIST,
                                                    )
                                                ) {
                                                    DiscoverBrowseTarget.ARTIST -> openArtist(playlistId)
                                                    DiscoverBrowseTarget.ALBUM -> openAlbum(playlistId)
                                                    DiscoverBrowseTarget.PLAYLIST -> openYtPlaylist(playlistId.toPlaylistId())
                                                }
                                            }
                                            !content.browseId.isNullOrBlank() -> {
                                                val browseId = content.browseId!!
                                                when (
                                                    resolveDiscoverBrowseTarget(
                                                        id = browseId,
                                                        sectionTitle = sectionTitle,
                                                        defaultTarget = DiscoverBrowseTarget.ALBUM,
                                                    )
                                                ) {
                                                    DiscoverBrowseTarget.ARTIST -> openArtist(browseId)
                                                    DiscoverBrowseTarget.ALBUM -> openAlbum(browseId)
                                                    DiscoverBrowseTarget.PLAYLIST -> openYtPlaylist(browseId.toPlaylistId())
                                                }
                                            }
                                            else -> Unit
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            is Resource.Error -> {
                val msg = (homeRes as Resource.Error<List<HomeItem>>).message
                if (msg == LOADING) {
                    item {
                        Spacer(Modifier.height(12.dp))
                        WearLoadingState("Loading recommendations...")
                    }
                } else {
                    val friendly = context.friendlyNetworkError(msg)
                    item {
                        Spacer(Modifier.height(12.dp))
                        WearErrorState(message = friendly)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Tip: try logging in from Accounts if this keeps failing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerHeader(
    title: String,
    artist: String,
    isPlaying: Boolean,
    isLoading: Boolean,
    hasNext: Boolean,
    hasPrev: Boolean,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Open player", onClick = onOpenNowPlaying)
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                    shape = RoundedCornerShape(18.dp),
                )
                .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.clickable(onClick = onOpenNowPlaying),
        )
        if (artist.isNotBlank()) {
            Text(
                text = artist,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
            )
        }

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrev, enabled = hasPrev) {
                Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous")
            }
            IconButton(onClick = onPlayPause) {
                PlaybackControlIcon(isPlaying = isPlaying, isLoading = isLoading && !isPlaying)
            }
            IconButton(onClick = onNext, enabled = hasNext) {
                Icon(Icons.Filled.SkipNext, contentDescription = "Next")
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onOpenNowPlaying, modifier = Modifier.weight(1f)) {
                Text("Open player", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
            IconButton(onClick = onOpenQueue, modifier = Modifier.size(48.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp))) {
                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Open queue", modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun ContentRow(
    content: Content,
    onClick: () -> Unit,
) {
    val artist = content.artists?.joinToString { it.name }.orEmpty()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                    shape = RoundedCornerShape(16.dp),
                ).border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(16.dp),
                ).padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Text(
            text = content.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (artist.isNotBlank()) {
            Text(
                text = artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun Content.toTrack(): Track =
    Track(
        album = this.album,
        artists = this.artists,
        duration = null,
        durationSeconds = this.durationSeconds,
        isAvailable = true,
        isExplicit = this.isExplicit ?: false,
        likeStatus = null,
        thumbnails = this.thumbnails,
        title = this.title,
        videoId = this.videoId ?: "",
        videoType = null,
        category = null,
        feedbackTokens = null,
        resultType = null,
        year = null,
    )

private fun String.isArtistBrowseId(): Boolean =
    this.startsWith("UC") ||
        this.startsWith("MPLAUC") ||
        this.startsWith("FEmusic_library_privately_owned_artist")

private enum class DiscoverBrowseTarget {
    ARTIST,
    ALBUM,
    PLAYLIST,
}

private fun resolveDiscoverBrowseTarget(
    id: String,
    sectionTitle: String,
    defaultTarget: DiscoverBrowseTarget,
): DiscoverBrowseTarget =
    when {
        id.isArtistBrowseId() || sectionTitle.isArtistSectionTitle() -> DiscoverBrowseTarget.ARTIST
        id.isAlbumBrowseId() -> DiscoverBrowseTarget.ALBUM
        id.isPlaylistBrowseId() -> DiscoverBrowseTarget.PLAYLIST
        else -> defaultTarget
    }

private fun String.isAlbumBrowseId(): Boolean =
    this.startsWith("MPRE") || this.startsWith("OLAK5uy_")

private fun String.isPlaylistBrowseId(): Boolean =
    this.startsWith("VL") ||
        this.startsWith("PL") ||
        this.startsWith("RD") ||
        this.startsWith("UU") ||
        this.startsWith("LM")

private fun String.isArtistSectionTitle(): Boolean = this.contains("artist", ignoreCase = true)

private fun String.toPlaylistId(): String =
    when {
        this.startsWith("VL") -> this
        this.isPlaylistBrowseId() -> "VL$this"
        else -> this
    }
