package com.maxrave.simpmusic.wear.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.*
import com.maxrave.common.*
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.offline.*
import com.maxrave.simpmusic.wear.ui.components.*
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
fun DownloadsScreen(mediaPlayerHandler: MediaPlayerHandler, onBack: () -> Unit, openNowPlaying: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val service = remember { WatchDownloads(context) }
    var route by rememberSaveable { mutableStateOf("") }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var loadError by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val removal by WatchDownloadRemoval.state.collectAsStateWithLifecycle()
    val blocked = busy || removal.running
    val currentBusy by rememberUpdatedState(blocked)
    var clearRevision by rememberSaveable { mutableLongStateOf(-1) }
    var revision by remember { mutableIntStateOf(0) }
    var mutationVersion by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()

    BackHandler(route.isNotEmpty() || blocked) { if (!blocked) route = if (route == "clear") "storage" else "" }
    if (route == "settings") { WatchDownloadSettings { route = "" }; return }
    if (route == "playlists") { OfflinePlaylistsScreen(mediaPlayerHandler, { route = "" }, openNowPlaying); return }
    if (route.startsWith("collection:")) {
        DownloadCollectionScreen(route.removePrefix("collection:"), mediaPlayerHandler, openNowPlaying) { route = "" }
        return
    }

    fun act(block: suspend () -> Unit) {
        if (blocked) return
        mutationVersion++; busy = true; error = ""
        scope.launch {
            try { block(); revision++ }
            catch (cancelled: CancellationException) {
                if (cancelled is TimeoutCancellationException) error = "This took too long. Try again."
                else throw cancelled
            }
            catch (failure: Exception) { error = failure.message ?: "Couldn’t update downloads. Try again." }
            finally { busy = false }
        }
    }
    LaunchedEffect(owner, revision, route, removal.revision) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val version = mutationVersion
                try {
                    if (!currentBusy) {
                        val fresh = withContext(Dispatchers.IO) { service.status() }
                        if (!currentBusy && version == mutationVersion) { data = fresh; loadError = "" }
                    }
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (!currentBusy && version == mutationVersion) loadError = "Couldn’t read downloads. Refresh to try again." }
                delay(5_000)
            }
        }
    }
    LaunchedEffect(removal.running, removal.revision) {
        if (!removal.running && clearRevision >= 0 && removal.revision > clearRevision) {
            if (route == "clear") route = "storage"
            clearRevision = -1
        }
    }
    val feedback = error.ifBlank { removal.error.ifBlank { loadError } }

    if (route == "clear") {
        WearList {
            item { WearScreenHeader("Clear downloaded audio?", onBack = { if (!blocked) route = "storage" }) }
            item { Text("Playback will pause. Downloaded audio and unfinished files will be removed. Saved collections stay paused, so they won’t immediately download again.", style = MaterialTheme.typography.bodySmall) }
            if (feedback.isNotBlank()) item { Text(feedback, color = MaterialTheme.colorScheme.error) }
            item { FilledTonalButton(enabled = !blocked, modifier = Modifier.fillMaxWidth(), onClick = {
                mutationVersion++; clearRevision = removal.revision
                WatchDownloadRemoval.clear(context, mediaPlayerHandler)
            }) { Text(if (removal.running) "Clearing…" else "Clear audio") } }
            item { FilledTonalButton(enabled = !blocked, modifier = Modifier.fillMaxWidth(), onClick = { route = "storage" }) { Text("Keep downloads") } }
        }
        return
    }

    if (route == "storage") {
        WearList {
            item { WearScreenHeader("Storage", onBack = { if (!blocked) route = "" }) }
            if (feedback.isNotBlank()) item {
                Text(feedback, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(enabled = !blocked, modifier = Modifier.fillMaxWidth(), onClick = { error = ""; loadError = ""; WatchDownloadRemoval.dismissError(); revision++ }) {
                    Text("Refresh storage", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
                }
            }
            if (data == null) item { WearLoadingState("Reading storage…") }
            data?.let { snapshot ->
                item { WatchStorageCard(snapshot, compact = true) }
                item { Text("Rest includes the system, apps, caches and other files.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            item { FilledTonalButton(enabled = !blocked && (data?.optLong("cacheBytes") ?: 0) > 0, modifier = Modifier.fillMaxWidth(),
                onClick = { route = "clear" }) { Text("Clear downloaded audio…") } }
        }
        return
    }

    val snapshot = data
    val rows = snapshot?.optJSONArray("collections")?.let { array -> (0 until array.length()).map { array.getJSONObject(it) } }.orEmpty()
    val files = rows.firstOrNull { it.optBoolean("filesOnly") }
    val collections = rows.filterNot { it.optBoolean("filesOnly") }
    val ready = files?.optInt("ready") ?: 0
    val active = files?.optInt("active") ?: 0
    val failed = files?.optInt("failed") ?: 0
    val waiting = files?.optInt("waiting") ?: 0
    WearList(state = list) {
        item { WearScreenHeader("Downloads", onBack = { if (!blocked) onBack() }) }
        if (feedback.isNotBlank()) item {
            Text(feedback, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            FilledTonalButton(enabled = !blocked, modifier = Modifier.fillMaxWidth(), onClick = { error = ""; loadError = ""; WatchDownloadRemoval.dismissError(); revision++ }) {
                Text("Refresh", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        if (snapshot == null) { item { WearLoadingState("Reading downloads…") }; return@WearList }
        item {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.OfflinePin, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text("$ready ${if (ready == 1) "song" else "songs"} ready", style = MaterialTheme.typography.titleSmall)
                }
                Text(when {
                    active > 0 -> "$active downloading" + if (waiting > 0) " · $waiting waiting" else ""
                    snapshot.optBoolean("offline") -> "Offline mode · downloads paused"
                    waiting > 0 -> "$waiting waiting to download"
                    ready > 0 -> "Available without a connection"
                    else -> "Save music for later"
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (failed > 0) Text("$failed ${if (failed == 1) "file needs" else "files need"} attention", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        item { Button(enabled = ready > 0 && !blocked, modifier = Modifier.fillMaxWidth(), onClick = { act {
            OfflineLibrary(context).play(mediaPlayerHandler, shuffle = true); openNowPlaying()
        } }) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Shuffle, null, Modifier.size(20.dp)); Text("Shuffle downloads")
        } } }
        item { DownloadEntry("Saved tracks", if (ready > 0) "$ready ready · ${Formatter.formatShortFileSize(context, snapshot.optLong("savedMusicBytes", snapshot.optLong("cacheBytes")))}"
            else "Progress, waiting and failed files", Icons.Filled.MusicNote, enabled = !blocked) { route = "collection:files" } }

        if (collections.isNotEmpty()) {
            item { Text("Your collections", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp)) }
            items(collections.size, key = { collections[it].getString("id") }) { index ->
                val row = collections[index]
                DownloadCollectionCard(row, enabled = !blocked) { route = "collection:${row.getString("id")}" }
            }
        } else item { Text("Download a playlist or keep a queue offline to see it here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { DownloadEntry("Saved playlists", "Play and manage saved collections", Icons.Filled.QueueMusic, enabled = !blocked) { route = "playlists" } }
        item { DownloadEntry("Storage", "${Formatter.formatShortFileSize(context, snapshot.optLong("freeBytes"))} free on your watch", Icons.Filled.Storage, enabled = !blocked) { route = "storage" } }
        item { DownloadEntry("Download settings", "Quality, connection and limits", Icons.Filled.Tune, enabled = !blocked) { route = "settings" } }
    }
}

@Composable
private fun DownloadEntry(title: String, subtitle: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DownloadCollectionCard(row: JSONObject, enabled: Boolean = true, onClick: () -> Unit) {
    val total = row.optInt("total")
    val ready = row.optInt("ready")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (ready == total && total > 0) Icons.Filled.CheckCircle else if (row.optBoolean("paused")) Icons.Filled.PauseCircle else Icons.Filled.Download,
                null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(row.optString("title"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text("$ready / $total ready", style = MaterialTheme.typography.bodySmall)
        ThinProgressBar(if (total > 0) ready.toFloat() / total else 0f)
        Text(row.optString("message"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
