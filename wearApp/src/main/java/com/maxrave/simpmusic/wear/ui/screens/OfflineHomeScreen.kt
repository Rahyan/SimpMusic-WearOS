package com.maxrave.simpmusic.wear.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.offline.*
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import kotlinx.coroutines.*

/** Offline navigation never composes online discovery/search screens. */
@Composable
internal fun OfflineHomeScreen(handler: MediaPlayerHandler, requestedRoute: String?, onRouteHandled: () -> Unit) {
    val context = LocalContext.current
    val mode = remember { OfflineMode(context) }
    val library = remember { OfflineLibrary(context) }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var page by remember { mutableStateOf("home") }
    var tab by remember { mutableStateOf("Songs") }
    var tracks by remember { mutableStateOf(emptyList<Track>()) }
    var collections by remember { mutableStateOf(emptyList<DownloadCollection>()) }
    var selected by remember { mutableStateOf<List<Track>?>(null) }
    var title by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    fun act(block: suspend () -> Unit) { scope.launch {
        try { error = ""; block() } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t open saved music." }
    } }
    LaunchedEffect(requestedRoute) {
        if (requestedRoute == "now_playing") { page = "player"; onRouteHandled() }
        else if (requestedRoute == "downloads") { page = "downloads"; onRouteHandled() }
    }
    LaunchedEffect(owner, page) {
        if (page != "home") return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try {
                    tracks = withContext(Dispatchers.IO) { library.tracks() }
                    collections = withContext(Dispatchers.IO) { WatchDownloads(context).collections() }
                } catch (e: Exception) { if (e is CancellationException) throw e; error = "Couldn’t read downloaded music." }
                finally { loading = false }
                delay(5_000)
            }
        }
    }
    BackHandler(page != "home" || selected != null) { if (page != "home") page = "home" else selected = null }
    when (page) {
        "player" -> NowPlayingScreen(handler, { page = "home" }, { page = "volume" }, { page = "queue" })
        "queue" -> QueueScreen(handler) { page = "home" }
        "volume" -> VolumeScreen { page = "player" }
        "updates" -> UpdatesScreen(onBack = { page = "home" })
        "downloads" -> DownloadsScreen(handler, { page = "home" }, { page = "player" })
        else -> WearList {
            item { WearScreenHeader(if (selected != null) title else "Offline music", onBack = if (selected != null) ({ selected = null }) else null) }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
            if (selected == null) {
                item { OutlinedButton(onClick = { act { library.play(handler, shuffle = true); page = "player" } }, enabled = tracks.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Shuffle downloads") } }
                item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { page = "player" }) { Text("Player") }
                    TextButton(onClick = { page = "queue" }) { Text("Queue") }
                } }
                item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    listOf("Songs", "Albums", "Lists").forEach { value -> TextButton(onClick = { tab = value }) { Text(value, color = if (tab == value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
                } }
                item { Text("${tracks.size} songs on your watch", style = MaterialTheme.typography.bodySmall) }
                item { TextButton(onClick = { page = "downloads" }) { Text("Manage downloads") } }
                item { TextButton(onClick = { page = "updates" }, modifier = Modifier.fillMaxWidth()) { Text("App updates") } }
                item { TextButton(onClick = { act { mode.setEnabled(false) } }) { Text("Turn off offline mode") } }
                if (loading) item { CircularProgressIndicator(Modifier.size(24.dp)) }
                if (!loading && tracks.isEmpty()) item { Text("No saved music yet. Turn off offline mode to download songs.", style = MaterialTheme.typography.bodySmall) }
            }
            val selection = selected
            when {
                selection != null -> {
                    item { OutlinedButton(enabled = selection.isNotEmpty(), onClick = { act { library.play(handler, selection, true); page = "player" } }, modifier = Modifier.fillMaxWidth()) { Text("Shuffle this selection") } }
                    items(selection.size) { index -> val track = selection[index]
                        OutlinedButton(onClick = { act { library.play(handler, selection.drop(index) + selection.take(index)); page = "player" } }, modifier = Modifier.fillMaxWidth()) { Text(track.title, maxLines = 2) }
                    }
                }
                tab == "Albums" -> {
                    val albums = tracks.filter { it.album != null }.groupBy { it.album!!.id }
                    if (albums.isEmpty()) item { Text("No album details are saved. Your downloads are in Songs.", style = MaterialTheme.typography.bodySmall) }
                    albums.values.forEach { album -> item { OutlinedButton(onClick = { selected = album; title = album.first().album!!.name }, modifier = Modifier.fillMaxWidth()) { Text(album.first().album!!.name, maxLines = 2) } } }
                }
                tab == "Lists" -> items(collections.size) { index ->
                    val p = collections[index]; val available = p.tracks.filter { t -> tracks.any { it.videoId == t.videoId } }
                    OutlinedButton(enabled = available.isNotEmpty(), onClick = { selected = available; title = p.title }, modifier = Modifier.fillMaxWidth()) {
                        Column { Text(p.title, maxLines = 2); Text("${available.size} / ${p.tracks.size} available", style = MaterialTheme.typography.bodySmall) }
                    }
                }
                else -> items(tracks.size) { index -> val track = tracks[index]
                    OutlinedButton(onClick = { act { library.play(handler, tracks.drop(index) + tracks.take(index)); page = "player" } }, modifier = Modifier.fillMaxWidth()) {
                        Column { Text(track.title, maxLines = 2); Text(track.artists?.joinToString { it.name }.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                    }
                }
            }
        }
    }
}
