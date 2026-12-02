package com.maxrave.simpmusic.wear.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.*
import com.maxrave.common.*
import com.maxrave.simpmusic.wear.offline.*
import com.maxrave.simpmusic.wear.tile.MusicShortcuts
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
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
    LaunchedEffect(reload) { try { data = service.status() } catch (e: Exception) { if (e is CancellationException) throw e; error = "Couldn’t load download settings." } }
    fun action(payload: JSONObject) { scope.launch {
        busy = true; error = ""
        try { data = service.action(payload) } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t save settings." }
        finally { busy = false }
    } }
    WearList {
        item { WearScreenHeader("Download settings", onBack = onBack) }
        if (error.isNotEmpty()) item { Text(error); TextButton(onClick = { reload++ }) { Text("Reload settings") } }
        item { OutlinedButton(enabled = !busy && data.has("offline"), onClick = { action(JSONObject().put("action", "offline").put("enabled", !data.optBoolean("offline"))) }, modifier = Modifier.fillMaxWidth()) {
            Text("Offline mode: ${if (data.optBoolean("offline")) "On" else "Off"}")
        } }
        item { Text("Use downloaded music only. Online browsing, downloads and refreshes pause. Undownloaded tracks leave the current queue.", style = MaterialTheme.typography.bodySmall) }
        item { OutlinedButton(enabled = !busy && data.has("offline"), onClick = { action(JSONObject().put("action", "policy").put("chargingOnly", !data.optBoolean("chargingOnly", true))) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (data.optBoolean("chargingOnly", true)) "Wi-Fi + charging" else "Any connection")
        } }
        item { Text("Connection policy for every watch download.", style = MaterialTheme.typography.bodySmall) }
        item { OutlinedButton(enabled = !busy && data.has("quality"), onClick = {
            action(JSONObject().put("action", "quality").put("quality", DownloadAudioQuality.fromWire(data.optString("quality")).next().wire))
        }, modifier = Modifier.fillMaxWidth()) { Text("Audio quality: ${DownloadAudioQuality.fromWire(data.optString("quality")).label}") } }
        item { Text("Low saves space. Applies to new downloads; saved and pending files keep their quality. Available formats vary by recording.", style = MaterialTheme.typography.bodySmall) }
        item { OutlinedButton(enabled = !busy && data.has("offline"), onClick = { action(JSONObject().put("action", "budget").put("budgetMb", nextOfflineSizeLimit(data.optInt("budgetMb")))) }, modifier = Modifier.fillMaxWidth()) {
            Text("Auto-download budget: ${offlineSizeLabel(data.optInt("budgetMb"))}", maxLines = 3)
        } }
        item { OutlinedButton(enabled = !busy && data.has("offline"), onClick = { action(JSONObject().put("action", "cleanup").put("enabled", !data.optBoolean("cleanup"))) }, modifier = Modifier.fillMaxWidth()) {
            Text("Auto cleanup: ${if (data.optBoolean("cleanup")) "On" else "Off"}")
        } }
        item { Text("Cleanup removes sync-owned files no longer selected. Manual, shared and queued music stays protected.", style = MaterialTheme.typography.bodySmall) }
        item { Text("${Formatter.formatShortFileSize(context, data.optLong("freeBytes"))} free", style = MaterialTheme.typography.bodySmall) }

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
