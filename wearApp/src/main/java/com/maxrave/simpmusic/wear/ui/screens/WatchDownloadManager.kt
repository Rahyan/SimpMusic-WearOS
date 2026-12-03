package com.maxrave.simpmusic.wear.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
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
import kotlinx.coroutines.*
import org.json.JSONObject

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
    LaunchedEffect(reload) { try { data = service.status() } catch (e: Exception) { if (e is CancellationException) throw e; error = "Couldn’t load download settings." } }
    fun action(payload: JSONObject, closeChoice: Boolean = false) { scope.launch {
        busy = true; error = ""
        try { data = service.action(payload); if (closeChoice) choice = null } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t save settings." }
        finally { busy = false }
    } }
    BackHandler(choice != null) { choice = null }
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
            item { WearScreenHeader(title, onBack = { choice = null }) }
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
        item { WearScreenHeader("Download settings", onBack = onBack) }
        if (error.isNotEmpty()) item { Text(error); TextButton(onClick = { reload++ }) { Text("Reload settings") } }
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
        if (data.has("freeBytes") && data.optLong("totalBytes") > 0) item {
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
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Watch storage", style = MaterialTheme.typography.labelMedium)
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
                Text("Rest includes the system, apps, caches and other files.", style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            }
        }

    }
}

@Composable
internal fun DownloadCollectionScreen(id: String, onBack: () -> Unit) {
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
    fun request() = JSONObject().put("id", id).put("offset", offset)
    fun act(block: suspend () -> Unit) { scope.launch {
        busy = true; error = ""
        try { block() } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t update downloads." }
        finally { busy = false }
    } }
    LaunchedEffect(id, offset, reload, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (!busy) try { data = withContext(Dispatchers.IO) { service.status(request()) } }
                catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t load downloads." }
                delay(4_000)
            }
        }
    }
    BackHandler(versions != null) { if (choice != null) choice = null else versions = null }
    WearList {
        item { WearScreenHeader(if (choice != null) "Use this recording?" else if (versions != null) "Other versions" else "Downloaded tracks", onBack = {
            if (choice != null) choice = null else if (versions != null) versions = null else onBack()
        }) }
        if (error.isNotEmpty()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
        val currentVersions = versions
        val chosen = choice
        when {
            chosen != null && currentVersions != null -> {
                item { Text(chosen.title, style = MaterialTheme.typography.titleMedium) }
                item { Text(chosen.subtitle) }
                item { Text("Remember this recording for this collection, including future syncs. Existing files stay available.", style = MaterialTheme.typography.bodySmall) }
                item { Button(enabled = !busy, onClick = { act {
                    data = service.replace(JSONObject(currentVersions.toString()).put("item", chosen.toJson()))
                    versions = null; choice = null; offset = 0; reload++
                } }, modifier = Modifier.fillMaxWidth()) { Text("Save and download") } }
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
                val tracks = data.optJSONArray("tracks")
                if (tracks == null) item { CircularProgressIndicator(Modifier.size(24.dp)) }
                items(tracks?.length() ?: 0) { index ->
                    val row = tracks!!.getJSONObject(index)
                    val original = CatalogItem.fromJson(row.getJSONObject("original"))
                    val track = CatalogItem.fromJson(row.getJSONObject("track"))
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
                if (offset > 0) item { TextButton(onClick = { offset = (offset - 20).coerceAtLeast(0) }) { Text("Previous tracks") } }
                if (data.optInt("nextOffset", -1) >= 0) item { TextButton(onClick = { offset = data.getInt("nextOffset") }) { Text("More tracks") } }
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
