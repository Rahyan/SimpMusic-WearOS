package com.maxrave.simpmusic.companion

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.maxrave.common.*
import kotlinx.coroutines.*
import org.json.JSONObject

private fun JSONObject.downloadRows(key: String): List<JSONObject> = optJSONArray(key)?.let { array -> (0 until array.length()).map { array.getJSONObject(it) } }.orEmpty()

@Composable
internal fun CompanionDownloads(nodeId: String, busy: Boolean,
    load: suspend (JSONObject) -> JSONObject, request: suspend (JSONObject) -> JSONObject,
    onPin: (CatalogItem) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val currentBusy by rememberUpdatedState(busy)
    var selected by rememberSaveable(nodeId) { mutableStateOf("") }
    var offset by rememberSaveable(nodeId, selected) { mutableIntStateOf(0) }
    var data by remember(nodeId) { mutableStateOf(JSONObject()) }
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var refreshError by remember(nodeId) { mutableStateOf("") }
    var mutationGeneration by remember(nodeId) { mutableLongStateOf(0L) }
    var reload by remember { mutableIntStateOf(0) }
    var versions by remember(nodeId) { mutableStateOf<JSONObject?>(null) }
    var chosen by remember(nodeId) { mutableStateOf<CatalogItem?>(null) }
    var confirmStop by remember { mutableStateOf<JSONObject?>(null) }
    val collections = data.downloadRows("collections")
    val collection = collections.firstOrNull { it.optString("id") == selected }
    fun query() = JSONObject().apply { if (selected.isNotBlank()) put("id", selected).put("offset", offset) }
    fun act(block: suspend () -> Unit) { if (busy || pending) return; mutationGeneration++; pending = true; error = ""; scope.launch {
        try { block() } catch (e: Exception) { if (e is CancellationException) throw e; error = e.message ?: "Couldn’t update watch downloads." }
        finally { pending = false }
    } }
    fun action(name: String, target: JSONObject? = null, extra: JSONObject = JSONObject()) = act {
        val payload = JSONObject(extra.toString()).put("operation", MusicToolOperation.DOWNLOAD_ACTION.name).put("action", name)
        target?.let { payload.put("id", it.getString("id")).put("revision", it.getString("revision")).put("offset", offset) }
        data = request(payload)
        if (data.optString("id") == selected) offset = data.optInt("offset", offset)
        if (name == "stop") { selected = ""; offset = 0; confirmStop = null }
        reload++
    }
    BackHandler(pending || selected.isNotBlank() || versions != null) {
        if (!pending) { if (chosen != null) chosen = null else if (versions != null) versions = null else { selected = ""; offset = 0 } }
    }
    LaunchedEffect(nodeId, selected, offset, reload, owner) {
        if (nodeId.isBlank()) { data = JSONObject(); return@LaunchedEffect }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (!currentBusy && !pending && versions == null && confirmStop == null) {
                    val generation = mutationGeneration
                    val requestedSelection = selected
                    val requestedOffset = offset
                    try {
                        val reply = load(query())
                        if (!pending && generation == mutationGeneration && selected == requestedSelection && offset == requestedOffset) {
                            data = reply
                            if (reply.optString("id") == selected) offset = reply.optInt("offset", offset)
                            refreshError = ""
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (generation == mutationGeneration && selected == requestedSelection && offset == requestedOffset)
                            refreshError = e.message ?: "Couldn’t refresh watch downloads."
                    }
                }
                delay(4_000)
            }
        }
    }
    confirmStop?.let { target -> CompanionDialog(onDismissRequest = { if (!pending) confirmStop = null }, dismissible = !pending,
        title = { Text("Stop keeping this offline?") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Completed files stay on your watch. Unfinished requests are cancelled when another selection doesn’t need them.")
            if (pending) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Electric)
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        } },
        confirmButton = { TextButton(enabled = !busy && !pending, onClick = { action("stop", target) }) { Text(if (pending) "Updating…" else "Stop keeping offline") } },
        dismissButton = { TextButton(enabled = !pending, onClick = { confirmStop = null }) { Text("Cancel") } }) }
    val candidates = versions
    if (candidates != null) CompanionDialog(onDismissRequest = { if (!pending) { versions = null; chosen = null } }, scrollable = chosen != null, dismissible = !pending,
        title = { Text(if (chosen == null) "Choose another recording" else "Remember this recording?") },
        text = {
            val choice = chosen
            if (choice != null) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(choice.title, fontWeight = FontWeight.Bold); Text(choice.subtitle)
                Text("This choice applies to this offline collection and survives future syncs. Existing files stay on your watch.")
                if (pending) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Electric)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            } else LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val rows = candidates.downloadRows("versions")
                if (rows.isEmpty()) item { Text("No matching recordings found. Try again later.") }
                items(rows.size) { index -> val item = CatalogItem.fromJson(rows[index])
                    Surface(onClick = { chosen = item }, enabled = !pending, shape = RoundedCornerShape(10.dp), color = Panel) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) { Text(item.title, fontWeight = FontWeight.SemiBold); Text(item.subtitle, fontSize = 12.sp, color = Muted) }
                    }
                }
            }
        },
        confirmButton = {
            if (chosen != null) TextButton(enabled = !busy && !pending, onClick = {
                val recording = chosen ?: return@TextButton
                act {
                data = request(JSONObject(candidates.toString()).put("operation", MusicToolOperation.DOWNLOAD_REPLACE.name).put("item", recording.toJson()))
                versions = null; chosen = null; offset = 0; reload++
            } }) { Text(if (pending) "Saving…" else "Save and download") }
        }, dismissButton = { TextButton(enabled = !pending, onClick = { if (chosen != null) chosen = null else versions = null }) { Text(if (chosen != null) "Back" else "Close") } })

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp,
        bottom = 24.dp + LocalCompanionDockInset.current), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (pending) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Electric) }
        if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        if (refreshError.isNotBlank()) item {
            Text(refreshError, color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !busy && !pending, onClick = { refreshError = ""; reload++ }) { Text("Refresh downloads") }
        }
        if (nodeId.isBlank()) { item { Text("Connect your watch to manage its downloads.", color = Muted) }; return@LazyColumn }
        if (!data.has("collections")) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (selected.isEmpty()) {
            item { Surface(shape = RoundedCornerShape(18.dp), color = Panel) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("ON YOUR WATCH", color = Blue, fontSize = 10.sp, letterSpacing = 2.sp)
                    if (data.optLong("totalBytes") > 0) {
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
                        Text("${Formatter.formatShortFileSize(context, usage.totalBytes)} total", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))) {
                            parts.filter { it.second > 0 }.forEach { (_, bytes, colour) ->
                                Box(Modifier.weight((bytes.toDouble() / usage.totalBytes).toFloat()).fillMaxHeight().background(colour))
                            }
                        }
                        parts.forEach { (label, bytes, colour) ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.size(8.dp).background(colour, RoundedCornerShape(2.dp)))
                                Text(label, Modifier.weight(1f), fontSize = 14.sp)
                                Text(Formatter.formatShortFileSize(context, bytes), fontSize = 14.sp)
                            }
                        }
                        Text("Rest includes the system, apps, caches and other files. Other downloads includes unfinished files.", color = Muted, fontSize = 12.sp)
                    } else Text("Reading watch storage…", color = Muted)
                }
            } }
            item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("Pause collections", Modifier.weight(1f), enabled = !busy && !pending && data.has("collections")) { action("pause_all") }
                Action("Resume / retry", Modifier.weight(1f), enabled = !busy && !pending && data.has("collections") && !data.optBoolean("offline")) { action("retry_all") }
            } }
            item { DownloadCollectionGrid(collections) { id -> selected = id; offset = 0 } }
            item { Text("Collection controls leave individual downloads alone. Open All download files to retry an individual failure.", color = Muted, fontSize = 12.sp) }
            if (data.has("collections") && collections.none { !it.optBoolean("filesOnly") }) item { Text("No saved collections yet. Download a playlist or keep a queue offline on your watch.", color = Muted) }
            item { Text("DOWNLOAD SETTINGS", color = Muted, fontSize = 11.sp, letterSpacing = 2.sp) }
            item { Action("Offline mode: ${if (data.optBoolean("offline")) "On" else "Off"}", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections")) {
                action("offline", extra = JSONObject().put("enabled", !data.optBoolean("offline")))
            } }
            item { Text("Downloaded music only. Browsing and downloads pause; undownloaded tracks leave the current queue.", color = Muted, fontSize = 12.sp) }
            item { Action(if (data.optBoolean("chargingOnly", true)) "Wi-Fi + charging" else "Any connection", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections")) {
                action("policy", extra = JSONObject().put("chargingOnly", !data.optBoolean("chargingOnly", true)))
            } }
            item { Action("Audio quality: ${com.maxrave.common.DownloadAudioQuality.fromWire(data.optString("quality")).label}", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("quality")) {
                action("quality", extra = JSONObject().put("quality", com.maxrave.common.DownloadAudioQuality.fromWire(data.optString("quality")).next().wire))
            } }
            item { Text("Low saves space. New downloads only; saved and pending files keep their quality. Available formats vary by recording.", color = Muted, fontSize = 12.sp) }
            item { Action("Auto-download budget: ${downloadBudgetLabel(data.optInt("budgetMb"))}", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections")) {
                val limits = listOf(0, 256, 512, 1024, 2048); action("budget", extra = JSONObject().put("budgetMb", limits[(limits.indexOf(data.optInt("budgetMb")) + 1) % limits.size]))
            } }
            item { Action("Auto cleanup: ${if (data.optBoolean("cleanup")) "On" else "Off"}", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections")) {
                action("cleanup", extra = JSONObject().put("enabled", !data.optBoolean("cleanup")))
            } }
            item { Text("Cleanup removes sync-owned files no longer selected. Manual, shared and queued music stays protected.", color = Muted, fontSize = 12.sp) }
            item { Action("Pin Shuffle downloads to a tile", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections")) {
                onPin(CatalogItem(CatalogKind.PLAYLIST, SHUFFLE_DOWNLOADS_ID, "Shuffle downloads", "All downloaded music"))
            } }
        } else {
            item { TextButton(onClick = { selected = ""; offset = 0 }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null); Spacer(Modifier.width(8.dp)); Text("All downloads") } }
            if (collection != null) {
                item { Text(collection.optString("title"), fontSize = 24.sp, fontWeight = FontWeight.Bold) }
                item { Text("${collection.optInt("ready")} / ${collection.optInt("total")} ready · ${collection.optString("message")}", color = Muted) }
                if (!collection.optBoolean("filesOnly")) item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action(if (collection.optBoolean("paused")) "Resume" else "Retry failed", Modifier.weight(1f), enabled = !busy && !pending && data.has("collections") && !data.optBoolean("offline")) { action("retry", collection) }
                    Action("Pause", Modifier.weight(1f), enabled = !busy && !pending && data.has("collections") && !collection.optBoolean("paused")) { action("pause", collection) }
                } }
                if (collection.optBoolean("canSetLimit", !collection.optBoolean("filesOnly") && !selected.startsWith("mix_"))) item { Action("Song limit: ${if (collection.optInt("limit") == 0) "All songs" else collection.optInt("limit")}", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections")) {
                    val limits = listOf(0, 50, 100, 250, 500, 1000); action("limit", collection, JSONObject().put("limit", limits[(limits.indexOf(collection.optInt("limit")) + 1) % limits.size]))
                } }
                if (selected == "queue") item { Action("Queue budget: ${downloadBudgetLabel(collection.optInt("budgetMb"))}", Modifier.fillMaxWidth(), enabled = !busy && !pending) {
                    val limits = listOf(0, 256, 512, 1024, 2048)
                    action("queue_budget", collection, JSONObject().put("budgetMb", limits[(limits.indexOf(collection.optInt("budgetMb")) + 1) % limits.size]))
                } }
                val tracks = data.downloadRows("tracks")
                items(tracks.size) { index -> val row = tracks[index]; val original = CatalogItem.fromJson(row.getJSONObject("original")); val track = CatalogItem.fromJson(row.getJSONObject("track"))
                    Surface(shape = RoundedCornerShape(12.dp), color = Panel) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(original.title, fontWeight = FontWeight.SemiBold)
                        if (row.optBoolean("replaced")) Text("Saved version: ${track.title}", color = Blue, fontSize = 12.sp)
                        Text(phoneDownloadRowLabel(row, context), color = Muted, fontSize = 12.sp)
                        if (!collection.optBoolean("filesOnly") && (row.optInt("state", -1) == 4 || row.optBoolean("replaced"))) Action("Find another version", Modifier.fillMaxWidth(), enabled = !busy && !pending && data.has("collections") && !data.optBoolean("offline")) { act {
                            versions = request(JSONObject().put("operation", MusicToolOperation.DOWNLOAD_VERSIONS.name).put("id", selected).put("revision", data.getString("revision")).put("originalId", original.id)); chosen = null
                        } }
                        if (collection.optBoolean("filesOnly") && row.optInt("state", -1) == 4) Action("Retry file", Modifier.fillMaxWidth(), enabled = !busy && !pending && !data.optBoolean("offline")) {
                            action("retry_file", extra = JSONObject().put("videoId", track.id))
                        }
                        if (row.optBoolean("replaced")) TextButton(enabled = !busy && !pending && data.has("collections") && !data.optBoolean("offline"), onClick = { act {
                            data = request(JSONObject().put("operation", MusicToolOperation.DOWNLOAD_REPLACE.name).put("id", selected).put("revision", data.getString("revision")).put("originalId", original.id)); offset = 0; reload++
                        } }) { Text("Use original recording") }
                    } }
                }
                item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (offset > 0) Action("Previous", Modifier.weight(1f), enabled = !busy && !pending) { offset = (offset - 20).coerceAtLeast(0) }
                    if (data.optInt("nextOffset", -1) >= 0) Action("More tracks", Modifier.weight(1f), enabled = !busy && !pending) { offset = data.getInt("nextOffset") }
                } }
                if (!collection.optBoolean("filesOnly")) item { TextButton(enabled = !busy && !pending && data.has("collections"), onClick = { error = ""; confirmStop = collection }) { Text("Stop keeping offline") } }
            }
        }
    }
}

@Composable
private fun DownloadCollectionGrid(collections: List<JSONObject>, onOpen: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 12.dp
        val minimumCardWidth = 180.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = if (maxWidth >= minimumCardWidth * 2 + gap) 2 else 1
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            collections.chunked(columns).forEach { row ->
                if (row.size == 1) {
                    CompanionDownloadCollectionCard(row.single(), Modifier.fillMaxWidth(), onOpen)
                } else {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach { collection ->
                            CompanionDownloadCollectionCard(collection, Modifier.weight(1f).fillMaxHeight(), onOpen)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompanionDownloadCollectionCard(collection: JSONObject, modifier: Modifier, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val ready = collection.optInt("ready")
    val total = collection.optInt("total")
    val active = collection.optInt("active")
    val waiting = collection.optInt("waiting")
    val failed = collection.optInt("failed")
    Surface(onClick = { onOpen(collection.getString("id")) }, modifier = modifier,
        shape = RoundedCornerShape(16.dp), color = Panel) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(collection.optString("title").ifBlank { "Download collection" }, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("$ready / $total ready · ${Formatter.formatShortFileSize(context, collection.optLong("bytes"))}", color = Muted)
            Text(collection.optString("message"), color = Blue, fontSize = 13.sp)
            if (active > 0 || waiting > 0 || failed > 0 || total == 0 || ready < total) {
                Text("$active downloading · $waiting waiting · $failed failed", color = Muted, fontSize = 12.sp)
            }
        }
    }
}

private fun downloadBudgetLabel(mb: Int) = when { mb == 0 -> "No limit"; mb >= 1024 -> "${mb / 1024} GB"; else -> "$mb MB" }
private fun phoneDownloadRowLabel(row: JSONObject, context: android.content.Context): String {
    val bytes = Formatter.formatShortFileSize(context, row.optLong("bytes")); val length = row.optLong("length", -1)
    return when (row.optInt("state", -1)) {
        3 -> "Available offline · $bytes"
        4 -> "Download failed"
        2 -> if (length > 0) "${(row.optLong("bytes").toDouble() / length * 100).toInt().coerceIn(0, 100)}% · $bytes / ${Formatter.formatShortFileSize(context, length)}" else "Downloading · $bytes"
        else -> "Waiting to download"
    }
}
