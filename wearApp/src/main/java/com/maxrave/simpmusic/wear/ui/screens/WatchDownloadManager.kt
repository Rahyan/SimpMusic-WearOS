package com.maxrave.simpmusic.wear.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.*
import com.maxrave.common.*
import com.maxrave.simpmusic.wear.offline.*
import com.maxrave.simpmusic.wear.tile.MusicShortcuts
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import com.maxrave.simpmusic.wear.ui.components.ThinProgressBar
import com.maxrave.simpmusic.wear.ui.components.WearLoadingState
import kotlinx.coroutines.*
import org.json.JSONObject
import com.maxrave.domain.utils.toTrack
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import kotlinx.coroutines.flow.first
import org.koin.core.context.GlobalContext

@Composable
internal fun WatchDownloadSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val service = remember { WatchDownloads(context) }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf(JSONObject()) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var choice by rememberSaveable { mutableStateOf<String?>(null) }
    var mutationVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        val version = mutationVersion
        try {
            val fresh = withContext(Dispatchers.IO) { service.status() }
            if (version == mutationVersion && !busy) { data = fresh; error = "" }
        } catch (e: Exception) { if (e is CancellationException) throw e; if (version == mutationVersion && !busy) error = "Couldn’t load download settings." }
    }
    fun action(payload: JSONObject, closeChoice: Boolean = false) {
        if (busy) return
        mutationVersion++; busy = true; error = ""
        scope.launch {
        try { data = withContext(Dispatchers.IO) { service.action(payload) }; if (closeChoice) choice = null } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t save settings." }
        finally { busy = false }
        }
    }
    BackHandler(busy || choice != null) { if (!busy) choice = null }
    val picker = choice
    if (picker != null) {
        val title = when (picker) { "policy" -> "Connection"; "quality" -> "Audio quality"; else -> "Auto-download budget" }
        val current = when (picker) { "policy" -> data.optBoolean("chargingOnly", true).toString(); "quality" -> data.optString("quality"); else -> data.optInt("budgetMb").toString() }
        val options = when (picker) {
            "policy" -> listOf("true" to "Wi-Fi + charging", "false" to "Any connection")
            "quality" -> DownloadAudioQuality.entries.map { it.wire to it.label }
            else -> listOf(0, 256, 512, 1024, 2048).map { it.toString() to offlineSizeLabel(it) }
        }
        WearList {
            item { WearScreenHeader(title, onBack = { if (!busy) choice = null }) }
            if (error.isNotEmpty()) item { Text(error) }
            items(options.size) { index -> val (value, label) = options[index]
                FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth().semantics {
                    role = Role.RadioButton; selected = current == value
                }, onClick = {
                    val payload = JSONObject().put("action", picker)
                    when (picker) { "policy" -> payload.put("chargingOnly", value == "true"); "quality" -> payload.put("quality", value); else -> payload.put("budgetMb", value.toInt()) }
                    action(payload, true)
                }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        if (current == value) Icon(androidx.compose.material.icons.Icons.Rounded.Check, "Selected", Modifier.size(20.dp))
                    }
                }
            }
        }
        return
    }
    WearList {
        item { WearScreenHeader("Download settings", onBack = { if (!busy) onBack() }) }
        if (error.isNotEmpty()) item {
            Text(error)
            FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { reload++ }) {
                Text("Reload settings", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        if (!data.has("offline")) {
            if (error.isEmpty()) item { WearLoadingState("Reading settings…") }
            return@WearList
        }
        item { SwitchButton(checked = data.optBoolean("offline"), enabled = !busy && data.has("offline"),
            onCheckedChange = { action(JSONObject().put("action", "offline").put("enabled", it)) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Offline mode") }, secondaryLabel = { Text("Downloads only") }) }
        item { Text("Use downloaded music while connected. Online browsing, downloads and refreshes pause. Only downloaded tracks stay in the watch queue.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth()) }
        item { FilledTonalButton(enabled = !busy && data.has("offline"), onClick = { choice = "policy" }, modifier = Modifier.fillMaxWidth()) {
            Column { Text("Connection"); Text(if (data.optBoolean("chargingOnly", true)) "Wi-Fi + charging" else "Any connection", style = MaterialTheme.typography.bodySmall) }
        } }
        item { FilledTonalButton(enabled = !busy && data.has("quality"), onClick = { choice = "quality" }, modifier = Modifier.fillMaxWidth()) {
            Column { Text("Audio quality"); Text(DownloadAudioQuality.fromWire(data.optString("quality")).label, style = MaterialTheme.typography.bodySmall) }
        } }
        item { Text("Low saves space. Applies to new downloads; saved and pending files keep their quality. Available formats vary by recording.", style = MaterialTheme.typography.bodySmall) }
        item { FilledTonalButton(enabled = !busy && data.has("offline"), onClick = { choice = "budget" }, modifier = Modifier.fillMaxWidth()) {
            Column { Text("Auto-download budget"); Text(offlineSizeLabel(data.optInt("budgetMb")), style = MaterialTheme.typography.bodySmall) }
        } }
        item { SwitchButton(checked = data.optBoolean("cleanup"), enabled = !busy && data.has("offline"),
            onCheckedChange = { action(JSONObject().put("action", "cleanup").put("enabled", it)) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Auto cleanup") }, secondaryLabel = { Text("Synced files only") }) }
        item { Text("Remove old synced files no longer selected. Manual, shared and queued songs stay protected.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth()) }
        item { WatchStorageCard(data) }

    }
}

@Composable
internal fun DownloadCollectionScreen(id: String, handler: com.maxrave.domain.mediaservice.handler.MediaPlayerHandler? = null, openNowPlaying: () -> Unit = {}, onBack: () -> Unit) {
    val context = LocalContext.current
    val service = remember { WatchDownloads(context) }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var data by remember(id) { mutableStateOf(JSONObject()) }
    var offset by rememberSaveable(id) { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var versions by remember(id) { mutableStateOf<JSONObject?>(null) }
    var choice by remember(id) { mutableStateOf<CatalogItem?>(null) }
    var picker by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var confirmStop by rememberSaveable(id) { mutableStateOf(false) }
    var selectedTrack by remember(id) { mutableStateOf<com.maxrave.domain.data.model.browse.album.Track?>(null) }
    var loadError by remember(id) { mutableStateOf("") }
    var mutationVersion by remember(id) { mutableIntStateOf(0) }
    var mixPlayableCount by remember(id) { mutableStateOf<Int?>(null) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val rows = data.optJSONArray("collections")
    val summary = rows?.let { array -> (0 until array.length()).map { array.getJSONObject(it) }.firstOrNull { it.optString("id") == id } }
    fun request() = JSONObject().put("id", id).put("offset", offset)
    val pageReady = data.optString("id") == id && data.optInt("offset", -1) == offset
    val showingTracks = selectedTrack == null && picker == null && !confirmStop && versions == null
    val needsInitialData = data.optString("id") != id
    fun act(block: suspend () -> Unit) { if (busy) return; mutationVersion++; busy = true; error = ""; scope.launch {
        try { block() } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t update downloads." }
        finally { busy = false }
    } }
    LaunchedEffect(id, offset, reload, owner, showingTracks, needsInitialData) {
        if (!showingTracks && !needsInitialData) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                if (!busy) {
                    val version = mutationVersion
                    val requestedOffset = offset
                    val pageRequest = JSONObject().put("id", id).put("offset", requestedOffset)
                    try {
                        val (fresh, playable) = withContext(Dispatchers.IO) {
                            // A refreshing mix can still play its previous verified generation.
                            val mix = if (id.startsWith("mix_")) OfflineMixes(context).status().firstOrNull { "mix_${it.mix.id}" == id } else null
                            service.status(pageRequest) to mix?.playableCount
                        }
                        // Clamp only the page this request still owns, never a newer user navigation.
                        if (!busy && version == mutationVersion && offset == requestedOffset) {
                            data = fresh; offset = fresh.getInt("offset"); mixPlayableCount = playable; loadError = ""
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (!busy && version == mutationVersion && offset == requestedOffset) loadError = e.message ?: "Couldn’t load downloads."
                    }
                }
                delay(4_000)
            }
        }
    }
    LaunchedEffect(id, offset, versions != null, choice != null, picker, confirmStop) { list.scrollToItem(0) }
    BackHandler(busy || versions != null || picker != null || confirmStop || selectedTrack != null) {
        if (!busy) when { selectedTrack != null -> selectedTrack = null; picker != null -> picker = null; confirmStop -> confirmStop = false; choice != null -> choice = null; else -> versions = null }
    }
    val openedTrack = selectedTrack
    if (openedTrack != null && handler != null) {
        SongDetailsScreen(openedTrack, handler, { selectedTrack = null }, onPlayRequested = {
            handler.loadMediaItem(openedTrack, Config.SONG_CLICK, null)
        }, onOpenNowPlaying = openNowPlaying)
        return
    }
    val selection = picker
    if (selection != null) {
        val options = if (selection == "limit") offlineSongLimits else listOf(0, 256, 512, 1024, 2048)
        val current = summary?.optInt(if (selection == "limit") "limit" else "budgetMb") ?: 0
        WearList {
            item { WearScreenHeader(if (selection == "limit") "Song limit" else "Download budget", onBack = { if (!busy) picker = null }) }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
            if (loadError.isNotBlank()) item {
                Text(loadError, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), onClick = { loadError = ""; reload++ }) {
                    Text("Refresh downloads", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
                }
            }
            if (summary == null) { if (loadError.isBlank()) item { WearLoadingState("Reading collection…") }; return@WearList }
            items(options.size) { index -> val value = options[index]
                FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton; selected = current == value }, onClick = { act {
                    val payload = JSONObject().put("id", id).put("revision", data.getString("revision"))
                    if (selection == "limit") payload.put("action", "limit").put("limit", value)
                    else payload.put("action", "queue_budget").put("budgetMb", value)
                    data = service.action(payload); offset = 0; picker = null
                } }) { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (selection == "limit") if (value == 0) "All songs" else "$value songs" else offlineSizeLabel(value), Modifier.weight(1f))
                    if (current == value) Icon(androidx.compose.material.icons.Icons.Rounded.Check, "Selected", Modifier.size(20.dp))
                } }
            }
        }
        return
    }
    if (confirmStop) {
        WearList {
            item { WearScreenHeader("Stop keeping offline?", onBack = { if (!busy) confirmStop = false }) }
            item { Text("This removes the saved selection. Completed files stay on the watch.", style = MaterialTheme.typography.bodySmall) }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
            if (loadError.isNotBlank()) item {
                Text(loadError, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), onClick = { loadError = ""; reload++ }) {
                    Text("Refresh downloads", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
                }
            }
            item { FilledTonalButton(enabled = !busy && data.has("revision"), modifier = Modifier.fillMaxWidth(), onClick = { act {
                service.action(JSONObject().put("action", "stop").put("id", id).put("revision", data.getString("revision"))); onBack()
            } }) { Text("Stop keeping offline") } }
            item { FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { confirmStop = false }) { Text("Keep selection") } }
        }
        return
    }
    WearList(state = list) {
        item { WearScreenHeader(if (choice != null) "Use this recording?" else if (versions != null) "Other versions" else "Downloaded tracks", onBack = {
            if (!busy) { if (choice != null) choice = null else if (versions != null) versions = null else onBack() }
        }) }
        if (error.isNotEmpty()) item { Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (loadError.isNotEmpty()) item {
            Text(loadError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { error = ""; loadError = ""; reload++ }) {
                Text("Refresh downloads", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        val currentVersions = versions
        val chosen = choice
        when {
            chosen != null && currentVersions != null -> {
                item { Text(chosen.title, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                item { Text(chosen.subtitle, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                item { Text("Remember this recording for this collection, including future syncs. Existing files stay available.", style = MaterialTheme.typography.bodySmall) }
                item { Button(enabled = !busy, onClick = { act {
                    data = service.replace(JSONObject(currentVersions.toString()).put("item", chosen.toJson()))
                    versions = null; choice = null; offset = 0; reload++
                } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Save and download", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                } }
            }
            currentVersions != null -> {
                val candidates = currentVersions.optJSONArray("versions")
                if (candidates == null || candidates.length() == 0) item { Text("No matching recordings found. Try again later.") }
                items(candidates?.length() ?: 0) { index ->
                    val candidate = CatalogItem.fromJson(candidates!!.getJSONObject(index))
                    OutlinedButton(onClick = { choice = candidate }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Column { Text(candidate.title, maxLines = 2); Text(candidate.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
                    }
                }
            }
            else -> {
                val tracks = data.optJSONArray("tracks").takeIf { pageReady }
                if (tracks == null && loadError.isEmpty()) item { WearLoadingState("Reading tracks…") }
                summary?.let { row ->
                    item { Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (id == "files") "Saved tracks" else row.optString("title"), style = MaterialTheme.typography.titleSmall)
                        Text("${row.optInt("ready")} / ${row.optInt("total")} ready", style = MaterialTheme.typography.bodySmall)
                        ThinProgressBar(if (row.optInt("total") > 0) row.optInt("ready").toFloat() / row.optInt("total") else 0f)
                        Text(row.optString("message"), style = MaterialTheme.typography.bodySmall)
                    } }
                    if (id != "files") {
                        if (handler != null) item { Button(enabled = !busy && pageReady && (mixPlayableCount ?: row.optInt("ready")) > 0, modifier = Modifier.fillMaxWidth(), onClick = { act {
                            if (id == "queue") OfflineQueue(context).play(handler) else OfflinePlaylists(context).play(id, handler)
                            openNowPlaying()
                        } }) { Text(if (id.startsWith("mix_")) "Play available mix" else "Play ready tracks") } }
                        if (row.optInt("ready") < row.optInt("total")) {
                            item { FilledTonalButton(enabled = !busy && pageReady && !WatchOfflinePolicy.enabled, modifier = Modifier.fillMaxWidth(), onClick = { act {
                                data = service.action(request().put("action", "retry").put("revision", data.getString("revision")))
                            } }) { Text(if (row.optBoolean("paused")) "Resume downloads" else "Retry missing tracks") } }
                            if (!row.optBoolean("paused")) item { FilledTonalButton(enabled = !busy && pageReady, modifier = Modifier.fillMaxWidth(), onClick = { act {
                                data = service.action(request().put("action", "pause").put("revision", data.getString("revision")))
                            } }) { Text("Pause downloads") } }
                        }
                    }
                }
                if (tracks?.length() == 0) item { Text("No download files yet. Save a song or playlist to get started.", style = MaterialTheme.typography.bodySmall) }
                items(tracks?.length() ?: 0) { index ->
                    val row = tracks!!.getJSONObject(index)
                    val original = CatalogItem.fromJson(row.getJSONObject("original"))
                    val track = CatalogItem.fromJson(row.getJSONObject("track"))
                    val canOpen = handler != null && row.optInt("state", -1) == DownloadHandler.STATE_COMPLETED
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable(enabled = canOpen && !busy, role = Role.Button, onClick = { act {
                            selectedTrack = withContext(Dispatchers.IO) { GlobalContext.get().get<com.maxrave.domain.repository.SongRepository>().getSongById(track.id).first()?.toTrack() }
                                ?: error("Track details are unavailable. Refresh downloads and try again.")
                        } }).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(original.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                        if (row.optBoolean("replaced")) Text("Saved version: ${track.title}", style = MaterialTheme.typography.bodySmall)
                        Text(downloadRowLabel(row, context), style = MaterialTheme.typography.bodySmall)
                        if (id != "files" && (row.optInt("state", -1) == 4 || row.optBoolean("replaced"))) OutlinedButton(enabled = !busy && !WatchOfflinePolicy.enabled, onClick = { act {
                            versions = service.versions(JSONObject().put("id", id).put("revision", data.getString("revision")).put("originalId", original.id))
                        } }, modifier = Modifier.fillMaxWidth()) { Text("Find another version") }
                        if (id == "files" && row.optInt("state", -1) == 4) OutlinedButton(enabled = !busy && !WatchOfflinePolicy.enabled, onClick = { act {
                            service.action(JSONObject().put("action", "retry_file").put("videoId", track.id)); reload++
                        } }, modifier = Modifier.fillMaxWidth()) { Text("Retry file") }
                        if (row.optBoolean("replaced")) OutlinedButton(enabled = !busy && !WatchOfflinePolicy.enabled, onClick = { act {
                            data = service.replace(JSONObject().put("id", id).put("revision", data.getString("revision")).put("originalId", original.id))
                            offset = 0; reload++
                        } }, modifier = Modifier.fillMaxWidth()) { Text("Use original recording") }
                    }
                }
                if (offset > 0) item { FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { offset = (offset - 20).coerceAtLeast(0) }) {
                    Text("Previous tracks", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
                } }
                if (pageReady && data.optInt("nextOffset", -1) >= 0) item { FilledTonalButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { offset = data.getInt("nextOffset") }) {
                    Text("More tracks", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
                } }
                if (id != "files" && summary != null) {
                    if (summary.optBoolean("canSetLimit")) item { FilledTonalButton(enabled = !busy && pageReady, modifier = Modifier.fillMaxWidth(), onClick = { picker = "limit" }) {
                        Text("Song limit: ${if (summary.optInt("limit") == 0) "All songs" else summary.optInt("limit")}")
                    } }
                    if (id == "queue") item { FilledTonalButton(enabled = !busy && pageReady, modifier = Modifier.fillMaxWidth(), onClick = { picker = "budget" }) { Text("Download budget") } }
                    item { FilledTonalButton(enabled = !busy && pageReady, modifier = Modifier.fillMaxWidth(), onClick = { confirmStop = true }) { Text("Stop keeping offline…") } }
                }
                if (WatchOfflinePolicy.enabled) item { Text("Turn off offline mode to retry or find another recording.", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

internal fun downloadRowLabel(row: JSONObject, context: android.content.Context): String {
    val bytes = row.optLong("bytes"); val length = row.optLong("length", -1)
    val amount = Formatter.formatShortFileSize(context, bytes)
    return when (row.optInt("state", -1)) {
        3 -> "Available offline · $amount"
        4 -> "Download failed"
        2 -> if (length > 0) "${(bytes.toDouble() / length * 100).toInt().coerceIn(0, 100)}% · $amount / ${Formatter.formatShortFileSize(context, length)}" else "Downloading · $amount"
        else -> "Waiting to download"
    }
}

@Composable
internal fun WatchStorageCard(data: JSONObject, compact: Boolean = false) {
    if (!data.has("freeBytes") || data.optLong("totalBytes") <= 0) return
    val context = LocalContext.current
    val usage = WatchStorageUsage.from(data.getLong("totalBytes"), data.getLong("freeBytes"), data.optLong("cacheBytes"),
        data.takeIf { it.has("savedMusicBytes") }?.getLong("savedMusicBytes"))
    val colours = MaterialTheme.colorScheme
    val savedMusic = usage.savedMusicBytes
    val otherDownloads = usage.otherDownloadBytes
    val parts = buildList {
        if (savedMusic != null) {
            add(Triple("Saved music", savedMusic, colours.primary))
            if (otherDownloads != null && otherDownloads > 0) add(Triple("Other downloads", otherDownloads, colours.secondary))
        } else add(Triple("Music downloads", usage.downloadBytes, colours.primary))
        add(Triple("Rest of watch", usage.otherBytes, colours.onSurfaceVariant))
        add(Triple("Free", usage.freeBytes, colours.surfaceContainerHigh))
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(if (compact) 10.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)) {
        if (!compact) Text("Watch storage", style = MaterialTheme.typography.labelMedium)
        Text("${Formatter.formatShortFileSize(context, usage.totalBytes)} total", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
            parts.filter { it.second > 0 }.forEach { (_, bytes, colour) ->
                Box(Modifier.weight((bytes.toDouble() / usage.totalBytes).toFloat()).fillMaxHeight().background(colour))
            }
        }
        parts.forEach { (label, bytes, colour) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(6.dp).background(colour, RoundedCornerShape(2.dp)))
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text(Formatter.formatShortFileSize(context, bytes), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!compact) Text("Rest includes the system, apps, caches and other files.", style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}
