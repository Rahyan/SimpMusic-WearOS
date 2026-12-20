package com.maxrave.simpmusic.wear.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.wearable.Wearable
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.auth.WearAccountManager
import com.maxrave.media3.history.ListeningHistory
import com.maxrave.simpmusic.wear.ui.screens.AccountsScreen
import com.maxrave.simpmusic.wear.ui.screens.WatchRewindInvitation
import com.maxrave.simpmusic.wear.ui.screens.AlbumBrowseScreen
import com.maxrave.simpmusic.wear.ui.screens.ArtistBrowseScreen
import com.maxrave.simpmusic.wear.ui.screens.DiscoverScreen
import com.maxrave.simpmusic.wear.ui.screens.DownloadedCollectionsScreen
import com.maxrave.simpmusic.wear.ui.screens.DownloadsScreen
import com.maxrave.simpmusic.wear.ui.screens.FavoritePodcastsScreen
import com.maxrave.simpmusic.wear.ui.screens.FollowedArtistsScreen
import com.maxrave.simpmusic.wear.ui.screens.FollowedReleasesScreen
import com.maxrave.simpmusic.wear.ui.screens.HomeScreen
import com.maxrave.simpmusic.wear.ui.screens.LibraryScreen
import com.maxrave.simpmusic.wear.ui.screens.LikedAlbumsScreen
import com.maxrave.simpmusic.wear.ui.screens.LikedPlaylistsScreen
import com.maxrave.simpmusic.wear.ui.screens.LikedSongsScreen
import com.maxrave.simpmusic.wear.ui.screens.LoginScreen
import com.maxrave.simpmusic.wear.ui.screens.NowPlayingScreen
import com.maxrave.simpmusic.wear.ui.screens.OnlinePlaylistsScreen
import com.maxrave.simpmusic.wear.ui.screens.PlaylistScreen
import com.maxrave.simpmusic.wear.ui.screens.PodcastEpisodesScreen
import com.maxrave.simpmusic.wear.ui.screens.QueueScreen
import com.maxrave.simpmusic.wear.ui.screens.RecentlyPlayedScreen
import com.maxrave.simpmusic.wear.ui.screens.SearchScreen
import com.maxrave.simpmusic.wear.ui.screens.VolumeScreen
import com.maxrave.simpmusic.wear.ui.screens.YtPlaylistScreen
import org.koin.core.context.GlobalContext
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import com.maxrave.simpmusic.wear.ui.util.isOnline
import com.maxrave.simpmusic.wear.ui.util.observeOnline
import java.util.concurrent.atomic.AtomicBoolean

private object Routes {
    const val DISCOVER = "discover"
    const val HOME = "home"
    const val SEARCH = "search"
    const val PLAYLISTS = "playlists"
    const val DOWNLOADS = "downloads"
    const val LIKED_SONGS = "liked_songs"
    const val RECENTLY_PLAYED = "recently_played"
    const val FOLLOWED_ARTISTS = "followed_artists"
    const val LIKED_ALBUMS = "liked_albums"
    const val FOLLOWED_RELEASES = "followed_releases"
    const val LIKED_PLAYLISTS = "liked_playlists"
    const val FAVORITE_PODCASTS = "favorite_podcasts"
    const val PODCAST_EPISODES = "podcast_episodes"
    const val DOWNLOADED_COLLECTIONS = "downloaded_collections"
    const val NOW_PLAYING = "now_playing"
    const val QUEUE = "queue"
    const val LIBRARY = "library"
    const val PLAYLIST = "playlist"
    const val YT_PLAYLIST = "yt_playlist"
    const val ALBUM = "album"
    const val ARTIST = "artist"
    const val VOLUME = "volume"
    const val ACCOUNTS = "accounts"
    const val UPDATES = "updates"
    const val LOGIN = "login"
}

private const val PATH_SYNC_LOGIN_FROM_PHONE = "/simpmusic/login/sync"
private fun encodeNavArg(value: String): String = Uri.encode(value)
private fun decodeNavArg(value: String?): String? = value?.let(Uri::decode)

@Composable
fun WearAppRoot(
    mediaPlayerHandler: MediaPlayerHandler,
    requestedRoute: String? = null,
    normalLaunch: Boolean = true,
    onRouteHandled: () -> Unit = {},
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val offlineStore = remember { com.maxrave.simpmusic.wear.offline.OfflineMode(context) }
    val offline by remember { offlineStore.observe() }.collectAsStateWithLifecycle(initialValue = offlineStore.enabled())
    val online by remember { context.observeOnline() }.collectAsStateWithLifecycle(initialValue = context.isOnline())
    val offlineBrowsing = offline || !online

    val updates = com.maxrave.simpmusic.wear.ui.screens.rememberWatchUpdates()
    var updateNotice by remember { mutableStateOf<com.maxrave.common.AppUpdate?>(null) }
    val updateLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(updateLifecycle, updates, offlineBrowsing) {
        updateLifecycle.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            updateNotice = if (offlineBrowsing) null else updates.automaticCheck()
        }
    }
    LaunchedEffect(requestedRoute) {
        if (requestedRoute == Routes.NOW_PLAYING || requestedRoute == Routes.DOWNLOADS) {
            navController.navigate(requestedRoute) { launchSingleTop = true }
            onRouteHandled()
        }
    }

    val accountRepository: AccountRepository = remember { GlobalContext.get().get() }
    val commonRepository: CommonRepository = remember { GlobalContext.get().get() }
    val dataStoreManager: DataStoreManager = remember { GlobalContext.get().get() }
    val loggedIn by dataStoreManager.loggedIn.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
    val startupGateOpen by (context.applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication)
        .sessionReady.collectAsStateWithLifecycle()
    val didAutoSyncAttempt = remember { AtomicBoolean(false) }
    val chooseProfile by dataStoreManager.getString(com.maxrave.common.KEY_WEAR_PROFILE_SELECTION_REQUIRED)
        .collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
    LaunchedEffect(chooseProfile, offlineBrowsing) {
        if (!offlineBrowsing && chooseProfile == DataStoreManager.TRUE) navController.navigate(Routes.ACCOUNTS) { launchSingleTop = true }
    }


    val updatePlayback by mediaPlayerHandler.controlState.collectAsStateWithLifecycle()
    val updateRoute by navController.currentBackStackEntryAsState()
    val history = remember(context) { ListeningHistory.get(context) }
    val rewind by history.state.collectAsStateWithLifecycle()
    // One automatic dialog per visit. A late update check must never replace the consent buttons.
    var showedRewind by rememberSaveable { mutableStateOf(false) }
    var showedUpdate by rememberSaveable { mutableStateOf(false) }

    // Best-effort: if the user is not signed in locally, request sync from paired phone once.
    LaunchedEffect(loggedIn, startupGateOpen, offlineBrowsing) {
        if (!startupGateOpen || offlineBrowsing) return@LaunchedEffect
        if (loggedIn == DataStoreManager.TRUE || dataStoreManager.getString(com.maxrave.common.KEY_WEAR_PROFILE_SELECTION_REQUIRED).first() == DataStoreManager.TRUE) return@LaunchedEffect
        if (dataStoreManager.getString(com.maxrave.common.WearCompanionBridge.KEY_WEAR_EXPLICIT_LOGOUT).first() == DataStoreManager.TRUE) return@LaunchedEffect
        if (didAutoSyncAttempt.getAndSet(true)) return@LaunchedEffect

        // Give startup restore a brief moment to update DataStore before asking the phone.
        delay(300L)

        val appCtx = context.applicationContext
        val nodeClient = Wearable.getNodeClient(appCtx)
        val messageClient = Wearable.getMessageClient(appCtx)

        nodeClient.connectedNodes
            .addOnSuccessListener { nodes ->
                nodes.forEach { node ->
                    messageClient.sendMessage(node.id, PATH_SYNC_LOGIN_FROM_PHONE, ByteArray(0))
                }
            }
    }

    AppScaffold(
        timeText = { TimeText() },
    ) {
        NavHost(
            navController = navController,
            startDestination = Routes.DISCOVER,
        ) {
            composable(Routes.DISCOVER) {
                DiscoverScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    offlineBrowsing = offlineBrowsing,
                    openSearch = { navController.navigate(Routes.SEARCH) },
                    openPlaylistsDirectory = { navController.navigate(Routes.PLAYLISTS) },
                    openDownloads = { navController.navigate(Routes.DOWNLOADS) },
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    openQueue = { navController.navigate(Routes.QUEUE) },
                    openLibrary = { navController.navigate(Routes.LIBRARY) },
                    openAccounts = { navController.navigate(Routes.ACCOUNTS) },
                    openYtPlaylist = { id -> navController.navigate("${Routes.YT_PLAYLIST}/${encodeNavArg(id)}") },
                    openAlbum = { id -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(id)}") },
                    openArtist = { id -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(id)}") },
                )
            }
            composable(Routes.HOME) {
                HomeScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    openQueue = { navController.navigate(Routes.QUEUE) },
                    openLibrary = { navController.navigate(Routes.LIBRARY) },
                )
            }
            composable(Routes.SEARCH) {
                if (offlineBrowsing) com.maxrave.simpmusic.wear.ui.screens.SavedMusicScreen(mediaPlayerHandler, "Search",
                    { navController.popBackStack() }, { navController.navigate(Routes.NOW_PLAYING) }, search = true)
                else
                SearchScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    openPlaylistDirectory = { navController.navigate(Routes.PLAYLISTS) },
                    openPlaylist = { id -> navController.navigate("${Routes.YT_PLAYLIST}/${encodeNavArg(id)}") },
                    openAlbum = { id -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(id)}") },
                    openArtist = { id -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(id)}") },
                )
            }
            composable(Routes.PLAYLISTS) {
                if (offlineBrowsing) com.maxrave.simpmusic.wear.ui.screens.SavedMusicScreen(mediaPlayerHandler, "Playlists",
                    { navController.popBackStack() }, { navController.navigate(Routes.NOW_PLAYING) }, search = true, collectionsOnly = true)
                else
                OnlinePlaylistsScreen(
                    onBack = { navController.popBackStack() },
                    openPlaylist = { id -> navController.navigate("${Routes.YT_PLAYLIST}/${encodeNavArg(id)}") },
                )
            }
            composable(Routes.DOWNLOADS) {
                DownloadsScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                )
            }
            composable(Routes.NOW_PLAYING) {
                NowPlayingScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                    onOpenVolumeSettings = { navController.navigate(Routes.VOLUME) },
                    onOpenQueue = { navController.navigate(Routes.QUEUE) },
                )
            }
            composable(Routes.VOLUME) {
                VolumeScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.QUEUE) {
                QueueScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.LIBRARY) {
                if (offlineBrowsing) com.maxrave.simpmusic.wear.ui.screens.SavedMusicScreen(mediaPlayerHandler, "Library",
                    { navController.popBackStack() }, { navController.navigate(Routes.NOW_PLAYING) })
                else
                LibraryScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                    openPlaylist = { id -> navController.navigate("${Routes.PLAYLIST}/${encodeNavArg(id.toString())}") },
                    openDownloads = { navController.navigate(Routes.DOWNLOADS) },
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    openSearch = { navController.navigate(Routes.SEARCH) },
                    openOnlinePlaylists = { navController.navigate(Routes.PLAYLISTS) },
                    openLikedSongs = { navController.navigate(Routes.LIKED_SONGS) },
                    openRecentPlays = { navController.navigate(Routes.RECENTLY_PLAYED) },
                    openFollowedArtists = { navController.navigate(Routes.FOLLOWED_ARTISTS) },
                    openLikedAlbums = { navController.navigate(Routes.LIKED_ALBUMS) },
                    openFollowedReleases = { navController.navigate(Routes.FOLLOWED_RELEASES) },
                    openLikedPlaylists = { navController.navigate(Routes.LIKED_PLAYLISTS) },
                    openFavoritePodcasts = { navController.navigate(Routes.FAVORITE_PODCASTS) },
                    openDownloadedCollections = { navController.navigate(Routes.DOWNLOADED_COLLECTIONS) },
                )
            }
            composable(Routes.LIKED_SONGS) {
                LikedSongsScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    openArtist = { artistId -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(artistId)}") },
                )
            }
            composable(Routes.RECENTLY_PLAYED) {
                RecentlyPlayedScreen(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onBack = { navController.popBackStack() },
                    openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    openArtist = { artistId -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(artistId)}") },
                )
            }
            composable(Routes.FOLLOWED_ARTISTS) {
                FollowedArtistsScreen(
                    onBack = { navController.popBackStack() },
                    openArtist = { artistId -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(artistId)}") },
                )
            }
            composable(Routes.LIKED_ALBUMS) {
                LikedAlbumsScreen(
                    onBack = { navController.popBackStack() },
                    openAlbum = { albumId -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(albumId)}") },
                )
            }
            composable(Routes.FOLLOWED_RELEASES) {
                FollowedReleasesScreen(
                    onBack = { navController.popBackStack() },
                    openAlbum = { albumId -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(albumId)}") },
                    openArtist = { artistId -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(artistId)}") },
                )
            }
            composable(Routes.LIKED_PLAYLISTS) {
                LikedPlaylistsScreen(
                    onBack = { navController.popBackStack() },
                    openPlaylist = { playlistId -> navController.navigate("${Routes.YT_PLAYLIST}/${encodeNavArg(playlistId)}") },
                )
            }
            composable(Routes.FAVORITE_PODCASTS) {
                FavoritePodcastsScreen(
                    onBack = { navController.popBackStack() },
                    openPodcast = { podcastId -> navController.navigate("${Routes.PODCAST_EPISODES}/${encodeNavArg(podcastId)}") },
                )
            }
            composable(Routes.DOWNLOADED_COLLECTIONS) {
                DownloadedCollectionsScreen(
                    onBack = { navController.popBackStack() },
                    openAlbum = { albumId -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(albumId)}") },
                    openPlaylist = { playlistId -> navController.navigate("${Routes.YT_PLAYLIST}/${encodeNavArg(playlistId)}") },
                    openLocalPlaylist = { playlistId -> navController.navigate("${Routes.PLAYLIST}/${encodeNavArg(playlistId.toString())}") },
                    openPodcast = { podcastId -> navController.navigate("${Routes.PODCAST_EPISODES}/${encodeNavArg(podcastId)}") },
                )
            }
            composable("${Routes.PODCAST_EPISODES}/{id}") { entry ->
                val id = decodeNavArg(entry.arguments?.getString("id"))
                if (!id.isNullOrBlank()) {
                    PodcastEpisodesScreen(
                        podcastId = id,
                        mediaPlayerHandler = mediaPlayerHandler,
                        onBack = { navController.popBackStack() },
                        openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    )
                }
            }
            composable("${Routes.PLAYLIST}/{id}") { entry ->
                val id = decodeNavArg(entry.arguments?.getString("id"))?.toLongOrNull()
                if (id != null) {
                    PlaylistScreen(
                        playlistId = id,
                        mediaPlayerHandler = mediaPlayerHandler,
                        onBack = { navController.popBackStack() },
                        openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    )
                }
            }
            composable("${Routes.YT_PLAYLIST}/{id}") { entry ->
                val id = decodeNavArg(entry.arguments?.getString("id"))
                if (!id.isNullOrBlank()) {
                    YtPlaylistScreen(
                        playlistId = id,
                        mediaPlayerHandler = mediaPlayerHandler,
                        onBack = { navController.popBackStack() },
                        openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                    )
                }
            }
            composable("${Routes.ALBUM}/{id}") { entry ->
                val id = decodeNavArg(entry.arguments?.getString("id"))
                if (!id.isNullOrBlank()) {
                    AlbumBrowseScreen(
                        browseId = id,
                        mediaPlayerHandler = mediaPlayerHandler,
                        onBack = { navController.popBackStack() },
                        openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                        openAlbum = { albumId -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(albumId)}") },
                        openArtist = { artistId -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(artistId)}") },
                    )
                }
            }
            composable("${Routes.ARTIST}/{id}") { entry ->
                val id = decodeNavArg(entry.arguments?.getString("id"))
                if (!id.isNullOrBlank()) {
                    ArtistBrowseScreen(
                        channelId = id,
                        mediaPlayerHandler = mediaPlayerHandler,
                        onBack = { navController.popBackStack() },
                        openNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                        openAlbum = { albumId -> navController.navigate("${Routes.ALBUM}/${encodeNavArg(albumId)}") },
                        openArtist = { artistId -> navController.navigate("${Routes.ARTIST}/${encodeNavArg(artistId)}") },
                        openPlaylist = { playlistId -> navController.navigate("${Routes.YT_PLAYLIST}/${encodeNavArg(playlistId)}") },
                    )
                }
            }
            composable(Routes.UPDATES) { com.maxrave.simpmusic.wear.ui.screens.UpdatesScreen(onBack = { navController.popBackStack() }) }
            composable(Routes.ACCOUNTS) {
                AccountsScreen(
                    onBack = { navController.popBackStack() },
                    openUpdates = { navController.navigate(Routes.UPDATES) },
                    openLogin = { navController.navigate(Routes.LOGIN) },
                )
            }
            composable(Routes.LOGIN) {
                LoginScreen(
                    onDone = { navController.popBackStack() },
                    onBack = { navController.popBackStack() },
                )
            }
        }

        if (startupGateOpen && chooseProfile != DataStoreManager.TRUE && !updatePlayback.isPlaying &&
            requestedRoute == null && updateRoute?.destination?.route == Routes.DISCOVER) {
            if (normalLaunch && rewind.showInvitation && !showedUpdate) {
                SideEffect { showedRewind = true }
                WatchRewindInvitation(history, rewind)
            } else if (!showedRewind && !rewind.busy) {
                updateNotice?.let { available ->
                    SideEffect { showedUpdate = true }
                    com.maxrave.simpmusic.wear.ui.screens.WatchUpdateDialog(available, updates) { updateNotice = null }
                }
            }
        }
    }
}
