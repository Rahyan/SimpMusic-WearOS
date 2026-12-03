package com.maxrave.simpmusic.wear.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.Text
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.offline.OfflinePlaylistState
import com.maxrave.simpmusic.wear.offline.OfflinePlaylists
import com.maxrave.simpmusic.wear.offline.OfflineMixes
import com.maxrave.simpmusic.wear.offline.OfflineMixStatus
import com.maxrave.simpmusic.wear.offline.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.maxrave.simpmusic.wear.ui.components.WearEmptyState
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

@Composable
fun KeepPlaylistOffline(id: String, title: String, tracks: List<Track>, complete: Boolean = true, retryDetails: (() -> Unit)? = null) {
    val context = LocalContext.current
    val store = remember { OfflinePlaylists(context) }
    val scope = rememberCoroutineScope()
    val state by remember(store) { store.observe() }.collectAsStateWithLifecycle(OfflinePlaylistState())
    val charging by remember(store) { store.observePolicy() }.collectAsStateWithLifecycle(true)
    val saved = state.playlists.firstOrNull { it.id == id }
    var draftLimit by rememberSaveable(id) { mutableIntStateOf(0) }
    val limit = saved?.trackLimit ?: draftLimit
    val selected = saved?.selectedTracks ?: com.maxrave.common.offlineSelection(tracks, limit)
    val owner = LocalLifecycleOwner.current
    val progress by produceState(OfflineDownloadProgress(), id, saved?.revision, saved?.updatedAt, owner) {
        if (saved == null) return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.IO) { (context.applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication).preparePlaybackCaches() }
            val downloads: DownloadHandler = GlobalContext.get().get()
            while (true) {
                value = withContext(Dispatchers.IO) { offlineDownloadProgress(selected.map { it.videoId }, downloads.completedAudioIds(), downloads.audioDownloadInventory()) }
                delay(5_000)
            }
        }
    }
    var busy by remember { mutableStateOf(false) }
    fun act(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (invalid: IllegalArgumentException) { Toast.makeText(context, invalid.message, Toast.LENGTH_LONG).show() }
            catch (_: Exception) { Toast.makeText(context, "Couldn’t update offline music. Try again.", Toast.LENGTH_SHORT).show() }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!complete) {
            Text("Some playlist details are unavailable.", style = MaterialTheme.typography.bodySmall)
            retryDetails?.let { retry -> OutlinedButton(onClick = retry, modifier = Modifier.fillMaxWidth()) { Text("Retry playlist details") } }
        }
        if (saved == null || (saved.partial && complete)) {
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy && tracks.isNotEmpty(), onClick = {
                act { store.pin(id, title, tracks, limit, partial = !complete) }
            }) { Text(when {
                !complete -> "Download ${selected.size} loaded songs"
                saved?.partial == true -> "Save complete playlist"
                else -> "Download playlist"
            }, maxLines = 3) }
            if (!complete) Text("Only the loaded songs will be saved. This won’t replace a complete offline playlist.", style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
            val next = nextOfflineSongLimit(limit)
            if (saved == null) draftLimit = next else act { store.setTrackLimit(id, next) }
        }) { Text("Song limit: ${if (limit == 0) "All songs" else limit}", maxLines = 2) }
        if (saved != null) {
            Text("${progress.ready} / ${selected.size} ready", style = MaterialTheme.typography.bodySmall)
            if (selected.size < saved.tracks.size) Text("First ${selected.size} of ${saved.tracks.size} songs selected", style = MaterialTheme.typography.labelSmall)
            if (progress.statusLabel.isNotEmpty()) Text(progress.statusLabel, style = MaterialTheme.typography.bodySmall)
            if (saved.partial) Text("Saved loaded songs · Full playlist not confirmed", style = MaterialTheme.typography.labelSmall)
            if (saved.paused) Text("Paused. Completed files stay available.", style = MaterialTheme.typography.bodySmall)
            else if (progress.ready < selected.size) Text(if (charging) "Wi-Fi + charging" else "Downloads when connected", style = MaterialTheme.typography.labelSmall)
            if (state.message.startsWith("Low storage") || state.message.startsWith("Auto-download budget")) {
                Text(state.message, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { act { store.settings(nextOfflineSizeLimit(state.budgetMb), state.removeStale) } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Auto-download budget: ${offlineSizeLabel(state.budgetMb)}", maxLines = 3)
                }
            }
            if (progress.ready < selected.size) {
                OutlinedButton(onClick = { act { store.retry(id) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (saved.paused) "Resume downloads" else "Retry downloads") }
                if (!saved.paused) OutlinedButton(onClick = { act { store.pause(id) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Pause downloads") }
            }
            OutlinedButton(onClick = { act { store.unpin(id) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Stop keeping offline") }
            Text("Completed files stay when you stop syncing.", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun OfflinePlaylistsScreen(handler: MediaPlayerHandler, onBack: () -> Unit, openNowPlaying: () -> Unit) {
    var detail by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    androidx.activity.compose.BackHandler(busy || detail.isNotEmpty()) { if (!busy) detail = "" }
    if (detail == "_settings") { WatchDownloadSettings { detail = "" }; return }
    if (detail.isNotEmpty()) { DownloadCollectionScreen(detail, handler, openNowPlaying) { detail = "" }; return }

    val context = LocalContext.current
    val store = remember { OfflinePlaylists(context) }
    val scope = rememberCoroutineScope()
    val state by remember(store) { store.observe() }.collectAsStateWithLifecycle(OfflinePlaylistState())
    val charging by remember(store) { store.observePolicy() }.collectAsStateWithLifecycle(true)
    val downloads: DownloadHandler = remember { GlobalContext.get().get() }
    val owner = LocalLifecycleOwner.current
    val mixes by produceState(emptyMap<String, OfflineMixStatus>(), owner, reload) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try { value = withContext(Dispatchers.IO) { OfflineMixes(context).status().associateBy { "mix_${it.mix.id}" } } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Couldn’t refresh saved mixes. Try refreshing downloads." }
                delay(5_000)
            }
        }
    }
    val inventory by produceState(emptyMap<String, DownloadHandler.AudioDownload>(), downloads, owner, reload) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try { value = withContext(Dispatchers.IO) { downloads.audioDownloadInventory() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Couldn’t refresh download progress. Try refreshing downloads." }
                delay(5_000)
            }
        }
    }
    val ready by produceState(emptySet<String>(), downloads, owner, reload) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try { value = withContext(Dispatchers.IO) { downloads.completedAudioIds() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Couldn’t verify downloaded music. Try refreshing downloads." }
                delay(5_000)
            }
        }
    }
    fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = ""
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Couldn’t update offline playlists. Try again." }
            finally { busy = false }
        }
    }

    WearList {
        item { WearScreenHeader("Saved playlists", onBack = { if (!busy) onBack() }) }
        if (error.isNotBlank()) item {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { error = ""; reload++ }) {
                Text("Refresh downloads", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        item { Text(if (charging) "Updates on Wi-Fi while charging" else "Updates when connected",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (state.message.isNotBlank()) item { Text(state.message, style = MaterialTheme.typography.bodySmall) }
        if (state.playlists.isEmpty()) item { WearEmptyState("No saved playlists", "Open a playlist and choose Download playlist.") }
        items(state.playlists.size, key = { state.playlists[it].id }) { index ->
            val playlist = state.playlists[index]
            val isMix = playlist.id.startsWith("mix_")
            val mix = mixes[playlist.id]
            val progress = offlineDownloadProgress(playlist.selectedTracks.map { it.videoId }, ready, inventory)
            val count = if (isMix) mix?.preparingReady ?: 0 else progress.ready
            val total = mix?.mix?.let { if (it.pending.isNotEmpty()) it.pending.size else it.tracks.size } ?: playlist.selectedTracks.size
            val message = when {
                playlist.paused -> "Paused. Completed files stay."
                mix != null -> mix.message
                playlist.partial -> "Loaded songs saved"
                playlist.id.startsWith("album_") -> "Saved album"
                else -> playlist.message
            }
            val row = org.json.JSONObject().put("title", playlist.title).put("ready", count).put("total", total)
                .put("paused", playlist.paused).put("message", message)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DownloadCollectionCard(row, enabled = !busy) { detail = playlist.id }
                androidx.wear.compose.material3.FilledTonalButton(modifier = Modifier.fillMaxWidth(),
                    enabled = !busy && (if (isMix) (mix?.playableCount ?: 0) > 0 else count > 0), onClick = {
                        act { store.play(playlist.id, handler); openNowPlaying() }
                    }) { Text("Play offline") }
            }
        }
        item { OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy && !com.maxrave.common.WatchOfflinePolicy.enabled && state.playlists.isNotEmpty(),
            onClick = { act { store.requestRefresh(); OfflineMixes(context).schedule(true) } }) { Text("Sync playlists") } }
        item { OutlinedButton(enabled = !busy, onClick = { detail = "_settings" }, modifier = Modifier.fillMaxWidth()) { Text("Download settings") } }
    }
}
