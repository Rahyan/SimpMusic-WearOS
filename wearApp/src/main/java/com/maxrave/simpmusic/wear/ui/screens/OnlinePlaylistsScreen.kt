package com.maxrave.simpmusic.wear.ui.screens

import android.app.Activity
import android.app.RemoteInput
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper
import com.maxrave.domain.data.model.searchResult.playlists.PlaylistsResult
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.simpmusic.wear.ui.components.WearEmptyState
import com.maxrave.simpmusic.wear.ui.components.WearErrorState
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearLoadingState
import com.maxrave.simpmusic.wear.ui.util.friendlyNetworkError
import kotlinx.coroutines.flow.collect
import org.koin.core.context.GlobalContext

private const val PLAYLIST_SEARCH_REMOTE_INPUT_KEY = "wear_playlist_search_query"

private object WearOnlinePlaylistsCache {
    var libraryPlaylists: List<PlaylistsResult> = emptyList()
    var mixedPlaylists: List<PlaylistsResult> = emptyList()
    var hasResolvedLibrary: Boolean = false
    var hasResolvedMixed: Boolean = false
    var scrollIndex: Int = 0
    var scrollOffset: Int = 0
}

@Composable
fun OnlinePlaylistsScreen(
    onBack: () -> Unit,
    openPlaylist: (String) -> Unit,
) {
    val context = LocalContext.current
    val playlistRepository: PlaylistRepository = remember { GlobalContext.get().get() }
    val searchRepository: SearchRepository = remember { GlobalContext.get().get() }
    val libraryPlaylists by playlistRepository.getLibraryPlaylist().collectAsStateWithLifecycle(initialValue = null)
    val mixedPlaylists by playlistRepository.getMixedForYou().collectAsStateWithLifecycle(initialValue = null)
    var cachedLibraryPlaylists by remember { mutableStateOf(WearOnlinePlaylistsCache.libraryPlaylists) }
    var cachedMixedPlaylists by remember { mutableStateOf(WearOnlinePlaylistsCache.mixedPlaylists) }

    LaunchedEffect(libraryPlaylists) {
        libraryPlaylists?.let {
            cachedLibraryPlaylists = it
            WearOnlinePlaylistsCache.libraryPlaylists = it
            WearOnlinePlaylistsCache.hasResolvedLibrary = true
        }
    }
    LaunchedEffect(mixedPlaylists) {
        mixedPlaylists?.let {
            cachedMixedPlaylists = it
            WearOnlinePlaylistsCache.mixedPlaylists = it
            WearOnlinePlaylistsCache.hasResolvedMixed = true
        }
    }

    var query by rememberSaveable { mutableStateOf("") }
    var retryRevision by remember { mutableIntStateOf(0) }
    val listState =
        rememberSaveable(query, saver = LazyListState.Saver) {
            LazyListState(
                firstVisibleItemIndex = WearOnlinePlaylistsCache.scrollIndex,
                firstVisibleItemScrollOffset = WearOnlinePlaylistsCache.scrollOffset,
            )
        }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                WearOnlinePlaylistsCache.scrollIndex = index
                WearOnlinePlaylistsCache.scrollOffset = offset
            }
    }
    var searchLoading by remember(query) { mutableStateOf(false) }
    var searchError by remember(query) { mutableStateOf<String?>(null) }
    var searchPlaylists by remember(query) { mutableStateOf<List<PlaylistsResult>>(emptyList()) }

    val keyboardLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
            val data = result.data ?: return@rememberLauncherForActivityResult
            val input = RemoteInput.getResultsFromIntent(data)
            val typed = input?.getCharSequence(PLAYLIST_SEARCH_REMOTE_INPUT_KEY)?.toString()?.trim().orEmpty()
            if (typed.isBlank()) return@rememberLauncherForActivityResult
            if (typed == query) retryRevision++ else query = typed
        }

    fun openWearKeyboard() {
        val remoteInputs =
            listOf(
                RemoteInput
                    .Builder(PLAYLIST_SEARCH_REMOTE_INPUT_KEY)
                    .setLabel("Search playlists")
                    .build(),
            )
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, remoteInputs)
        keyboardLauncher.launch(intent)
    }

    LaunchedEffect(query, retryRevision) {
        // A drag or rotary scroll must not cancel the search.
        listState.requestScrollToItem(0)
        if (query.isBlank()) {
            searchLoading = false
            searchError = null
            searchPlaylists = emptyList()
            return@LaunchedEffect
        }

        searchLoading = true
        searchError = null
        searchPlaylists = emptyList()
        var lastError: String? = null

        var directResults = emptyList<PlaylistsResult>()
        searchRepository.getSearchDataPlaylist(query).collect { values ->
            when (values) {
                is Resource.Success -> directResults = values.data.orEmpty()
                is Resource.Error -> lastError = values.message
            }
        }

        var featuredResults = emptyList<PlaylistsResult>()
        searchRepository.getSearchDataFeaturedPlaylist(query).collect { values ->
            when (values) {
                is Resource.Success -> featuredResults = values.data.orEmpty()
                is Resource.Error -> if (lastError.isNullOrBlank()) lastError = values.message
            }
        }

        searchPlaylists = (directResults + featuredResults).distinctBy { it.browseId }
        searchLoading = false
        if (searchPlaylists.isEmpty() && !lastError.isNullOrBlank()) {
            searchError = lastError
        }
    }

    WearList(state = listState) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(
                    text = "Playlists",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = { openWearKeyboard() },
                modifier = Modifier.weight(1f),
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text("Search playlists")
            }
            if (query.isNotBlank()) IconButton(onClick = { query = "" }) {
                Icon(Icons.Filled.Close, "Clear playlist search")
            }
            }
        }

        if (query.isNotBlank()) {
            item {
                Text(
                    text = "Search results for \"$query\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (searchLoading) {
                item { WearLoadingState("Searching playlists...") }
            } else if (searchPlaylists.isEmpty()) {
                item {
                    val msg = searchError
                    if (!msg.isNullOrBlank()) {
                        WearErrorState(
                            message = context.friendlyNetworkError(msg),
                            actionLabel = "Retry",
                            onAction = { retryRevision++ },
                        )
                    } else {
                        WearEmptyState("No playlists found.")
                    }
                }
            } else {
                items(searchPlaylists.size) { index ->
                    val playlist = searchPlaylists[index]
                    PlaylistRow(
                        playlist = playlist,
                        onClick = { openPlaylist(playlist.browseId) },
                    )
                }
            }
            return@WearList
        }

        val library = libraryPlaylists ?: cachedLibraryPlaylists
        val mixed = mixedPlaylists ?: cachedMixedPlaylists

        val hasSnapshot =
            WearOnlinePlaylistsCache.hasResolvedLibrary ||
                WearOnlinePlaylistsCache.hasResolvedMixed ||
                library.isNotEmpty() ||
                mixed.isNotEmpty()
        if (!hasSnapshot && libraryPlaylists == null && mixedPlaylists == null) {
            item { WearLoadingState("Loading online playlists...") }
            return@WearList
        }

        if (library.isEmpty() && mixed.isEmpty()) {
            item {
                WearEmptyState(
                    title = "No online playlists yet.",
                    hint = "Sign in and refresh library playlists from your phone account.",
                )
            }
            return@WearList
        }

        if (library.isNotEmpty()) {
            item {
                Text(
                    text = "Your library",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(library.size) { index ->
                val playlist = library[index]
                PlaylistRow(playlist = playlist, onClick = { openPlaylist(playlist.browseId) })
            }
        }

        if (mixed.isNotEmpty()) {
            item {
                Text(
                    text = "Mixed for you",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(mixed.size) { index ->
                val playlist = mixed[index]
                PlaylistRow(playlist = playlist, onClick = { openPlaylist(playlist.browseId) })
            }
        }
    }
}

@Composable
private fun PlaylistRow(
    playlist: PlaylistsResult,
    onClick: () -> Unit,
) {
    val subtitle = listOf(playlist.author, playlist.itemCount).filter { it.isNotBlank() }.joinToString(" • ")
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
            text = playlist.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
