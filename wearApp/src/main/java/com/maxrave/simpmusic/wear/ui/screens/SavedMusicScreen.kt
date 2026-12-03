package com.maxrave.simpmusic.wear.ui.screens

import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.*
import androidx.wear.input.RemoteInputIntentHelper
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.offline.*
import com.maxrave.simpmusic.wear.ui.components.*
import kotlinx.coroutines.*

internal data class SavedMusic(val tracks: List<Track> = emptyList(), val collections: List<DownloadCollection> = emptyList(),
    val loading: Boolean = true, val error: String = "")

@Composable
internal fun rememberSavedMusic(enabled: Boolean = true): SavedMusic {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val library = remember { OfflineLibrary(context) }
    return produceState(SavedMusic(), enabled, owner) {
        if (!enabled) return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    value = withContext(Dispatchers.IO) { SavedMusic(library.tracks(), WatchDownloads(context).collections(), false) }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    value = value.copy(loading = false, error = "Couldn’t read downloaded music.")
                }
                delay(5_000)
            }
        }
    }.value
}

/** Saved content in the normal navigation graph; no separate offline navigation shell. */
@Composable
internal fun SavedMusicScreen(handler: MediaPlayerHandler, title: String, onBack: () -> Unit,
    openNowPlaying: () -> Unit, search: Boolean = false, collectionsOnly: Boolean = false) {
    val context = LocalContext.current
    val library = remember { OfflineLibrary(context) }
    val saved = rememberSavedMusic()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(selected, query) { list.scrollToItem(0) }
    val ready = saved.tracks.associateBy { it.videoId }
    val groups = saved.collections.map { it.id to (it.title to it.tracks.mapNotNull { t -> ready[t.videoId] }) }
        .filter { it.second.second.isNotEmpty() }.toMap()
    val albumGroups = saved.tracks.filter { it.album != null }.groupBy { "album:" + it.album!!.id }
        .mapValues { (_, tracks) -> tracks.first().album!!.name to tracks }
    val allGroups = groups + albumGroups
    val selection = selected?.let { allGroups[it] }
    LaunchedEffect(selected, saved.loading, saved.error, allGroups.keys) {
        val selectedId = selected
        if (!saved.loading && saved.error.isBlank() && selectedId != null && selectedId !in allGroups) {
            selected = null
            error = "That saved collection is no longer available."
        }
    }
    fun back() { if (selected != null) selected = null else onBack() }
    BackHandler(onBack = ::back)
    val keyboard = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) query = result.data?.let(RemoteInput::getResultsFromIntent)
            ?.getCharSequence("saved_search")?.toString()?.trim().orEmpty()
    }
    fun play(tracks: List<Track>, shuffle: Boolean = false) { scope.launch {
        try { error = ""; library.play(handler, tracks, shuffle); openNowPlaying() }
        catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t play this download." }
    } }
    // A missing/restoring selection must never turn into an all-downloads play action.
    val selectedTracks = if (selected == null) saved.tracks else selection?.second.orEmpty()
    val tracks = selectedTracks.filter { track -> selection != null || query.isBlank() ||
        (track.title + " " + track.artists?.joinToString { it.name } + " " + track.album?.name).contains(query, ignoreCase = true) }
    val matchingGroups = groups.filter { query.isBlank() || it.value.first.contains(query, true) }
    val matchingAlbums = albumGroups.filter { query.isBlank() || it.value.first.contains(query, true) }
    WearList(state = list) {
        item { WearScreenHeader(selection?.first ?: title, "Downloaded music", ::back) }
        if (search && selection == null) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = {
                    val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
                    RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(RemoteInput.Builder("saved_search").setLabel(if (collectionsOnly) "Search playlists" else "Search downloads").build()))
                    keyboard.launch(intent)
                }, modifier = Modifier.weight(1f)) { Text(if (query.isBlank()) { if (collectionsOnly) "Search playlists" else "Search downloads" } else query, maxLines = 2) }
                if (query.isNotBlank()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "Clear search") }
            }
        }
        if (error.isNotBlank() || saved.error.isNotBlank()) item { Text(error.ifBlank { saved.error }) }
        if (saved.loading) item { WearLoadingState("Loading downloads…") }
        if (!saved.loading && saved.tracks.isEmpty()) item {
            WearEmptyState("No downloaded music yet.", "Download songs when you’re online. Your player and settings are still available.")
        }
        if (tracks.isNotEmpty() && !collectionsOnly) item {
            FilledTonalButton(onClick = { play(tracks, true) }, modifier = Modifier.fillMaxWidth()) { Text("Shuffle downloads") }
        }
        if (selection == null) {
            if (groups.isNotEmpty()) item { Text("Saved playlists", style = MaterialTheme.typography.titleSmall) }
            matchingGroups.forEach { (id, group) -> item {
                FilledTonalButton(onClick = { error = ""; selected = id }, modifier = Modifier.fillMaxWidth()) {
                    Column { Text(group.first, maxLines = 2); Text("${group.second.size} downloaded", style = MaterialTheme.typography.bodySmall) }
                }
            } }
            if (!collectionsOnly) {
                if (albumGroups.isNotEmpty()) item { Text("Albums", style = MaterialTheme.typography.titleSmall) }
                matchingAlbums.forEach { (id, group) -> item {
                    FilledTonalButton(onClick = { error = ""; selected = id }, modifier = Modifier.fillMaxWidth()) { Text(group.first, maxLines = 2) }
                } }
            }
        }
        if (!collectionsOnly || selection != null) {
            if (tracks.isNotEmpty()) item { Text("Songs", style = MaterialTheme.typography.titleSmall) }
            items(tracks.size) { index -> val track = tracks[index]
                FilledTonalButton(onClick = { play(tracks.drop(index) + tracks.take(index)) }, modifier = Modifier.fillMaxWidth()) {
                    Column { Text(track.title, maxLines = 2); Text(track.artists?.joinToString { it.name }.orEmpty(), maxLines = 1, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        if (!saved.loading && query.isNotBlank() && selection == null && matchingGroups.isEmpty() &&
            (collectionsOnly || (matchingAlbums.isEmpty() && tracks.isEmpty()))) item {
            WearEmptyState(if (collectionsOnly) "No matching saved playlists." else "No matching downloads.")
        }
        if (!saved.loading && saved.tracks.isNotEmpty() && collectionsOnly && groups.isEmpty() && query.isBlank()) item {
            WearEmptyState("No downloaded playlists yet.", "Individual saved songs are in Downloads.")
        }
    }
}
