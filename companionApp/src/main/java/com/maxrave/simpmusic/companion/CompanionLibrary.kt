package com.maxrave.simpmusic.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private fun JSONObject.rows(name: String): List<JSONObject> = optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
private fun operation(op: MusicToolOperation) = JSONObject().put("operation", op.name)

// A large editor document cannot travel in Android's saved-instance-state bundle.
internal class PlaylistEditorState : androidx.lifecycle.ViewModel() {
    var editor by mutableStateOf<JSONObject?>(null)
    var draftTitle by mutableStateOf<String?>(null)
    var dirty by mutableStateOf(false)
}

internal suspend fun readPlaylistPages(first: JSONObject, request: suspend (JSONObject) -> JSONObject): JSONObject {
    if (!first.has("nextOffset")) {
        require(!first.optBoolean("paged") || !first.optBoolean("editable") ||
            first.getJSONArray("tracks").length() == first.getInt("total")) { "Some tracks are missing. Refresh your playlist." }
        return first
    }
    val rows = first.getJSONArray("tracks")
    val id = first.getLong("id")
    val revision = first.getString("revision")
    val total = first.getInt("total")
    require(total in 1..MAX_EDIT_TRACKS && first.optInt("offset") == 0)
    var offset = 0
    var page = first
    while (page.has("nextOffset")) {
        val next = page.getInt("nextOffset")
        require(next == offset + PLAYLIST_PAGE_SIZE && next < total)
        page = request(operation(MusicToolOperation.PLAYLIST).put("id", id).put("paged", true)
            .put("offset", next).put("revision", revision))
        require(page.getLong("id") == id && page.getInt("offset") == next &&
            page.getInt("total") == total && page.getString("revision") == revision) {
            "Playlist changed during loading. Refresh your library."
        }
        if (!page.optBoolean("editable")) first.put("editable", false).put("notice", page.optString("notice"))
        page.rows("tracks").forEach { rows.put(it) }
        offset = next
    }
    first.remove("nextOffset")
    require(!first.optBoolean("editable") || rows.length() == total) { "Refresh to load all tracks before editing." }
    return first
}

@Composable
internal fun CompanionLibrary(nodeId: String, busy: Boolean, request: suspend (JSONObject) -> JSONObject,
    onBrowse: () -> Unit, onPlay: (CatalogItem) -> Unit, onPin: (CatalogItem) -> Unit,
    mixStatus: (suspend () -> JSONObject)? = null) {
    var tab by rememberSaveable { mutableStateOf("Playlists") }
    var reload by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf(JSONObject()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var statusError by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val state = remember(context, nodeId) {
        val owner = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<androidx.lifecycle.ViewModelStoreOwner>().firstOrNull()
        if (owner == null) PlaylistEditorState()
        else androidx.lifecycle.ViewModelProvider(owner)["playlist-$nodeId", PlaylistEditorState::class.java]
    }
    var editor by state::editor
    var draftTitle by state::draftTitle
    var dirty by state::dirty
    var confirmDiscard by remember { mutableStateOf(false) }
    var reloadAfterDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<JSONObject?>(null) }
    var mixEditor by rememberSaveable { mutableStateOf("") }
    var mixSaving by remember { mutableStateOf(false) }
    var mutationPending by remember { mutableStateOf(false) }
    val blocked = busy || mutationPending
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val currentBusy by rememberUpdatedState(blocked)
    fun closeEditor() { if (busy || mutationPending) return; reloadAfterDiscard = false; if (dirty) confirmDiscard = true else editor = null }
    fun run(block: suspend () -> Unit) { if (busy || mutationPending) return; mutationPending = true; message = ""; scope.launch {
        try { block() } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { message = error.message ?: "Couldn’t update your watch. Refresh before trying again." }
        finally { mutationPending = false }
    } }
    BackHandler(editor != null) { closeEditor() }
    LaunchedEffect(nodeId, tab, reload) {
        statusError = ""
        if (nodeId.isBlank()) { data = JSONObject(); message = "Connect your watch to manage its music."; return@LaunchedEffect }
        loading = true
        try {
            data = request(operation(when (tab) { "Shortcuts" -> MusicToolOperation.SHORTCUTS; "Offline mixes" -> MusicToolOperation.MIXES; else -> MusicToolOperation.PLAYLISTS }))
            val original = editor
            if (original != null && !dirty && !original.optBoolean("_new")) {
                val reply = request(operation(MusicToolOperation.PLAYLIST).put("id", original.getLong("id")))
                if (editor == original && !dirty) editor = reply
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { message = error.message ?: "Couldn’t load your watch library." }
        finally { loading = false }
    }
    LaunchedEffect(nodeId, tab, editor != null, mixEditor.isNotEmpty(), reload, owner) {
        if (nodeId.isBlank() || tab != "Offline mixes" || editor != null || mixEditor.isNotEmpty() || mixStatus == null) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(5_000)
                if (!currentBusy && !loading) {
                    try { data = mixStatus(); statusError = "" }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { statusError = "Couldn’t refresh mix status. Tap Refresh to try again." }
                }
            }
        }
    }
    if (confirmDiscard) CompanionDialog(onDismissRequest = { confirmDiscard = false }, title = { Text("Discard changes?") },
        text = { Text("These edits haven’t been saved to your watch.") },
        confirmButton = { TextButton(onClick = {
            confirmDiscard = false; dirty = false; draftTitle = null
            if (reloadAfterDiscard && editor?.optBoolean("_new") == false) reload++ else editor = null
            reloadAfterDiscard = false
        }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } })
    confirmDelete?.let { target ->
        CompanionDialog(onDismissRequest = { if (!mutationPending) confirmDelete = null }, dismissible = !mutationPending,
            title = { Text(if (tab == "Offline mixes") "Remove mix?" else "Delete playlist?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Downloaded music stays on your watch.")
                if (mutationPending) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Electric)
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
            } },
            confirmButton = { TextButton(enabled = !blocked, onClick = { run {
                request(operation(if (tab == "Offline mixes") MusicToolOperation.DELETE_MIX else MusicToolOperation.DELETE_PLAYLIST)
                    .put("id", target.get("id")).put("revision", target.getString("revision")))
                confirmDelete = null; editor = null; dirty = false; draftTitle = null; reload++
            } }) { Text(if (mutationPending) "Removing…" else "Remove") } },
            dismissButton = { TextButton(enabled = !mutationPending, onClick = { confirmDelete = null }) { Text("Cancel") } })
    }
    if (mixEditor.isNotEmpty()) MixDialog(JSONObject(mixEditor), blocked || mixSaving, message, onDismiss = { if (!mixSaving) mixEditor = "" }, onSave = { payload ->
        if (!mixSaving && !blocked) { mixSaving = true; run {
            try {
                request(payload.put("operation", MusicToolOperation.SAVE_MIX.name)); mixEditor = ""; reload++
                message = "Mix saved. It prepares on Wi-Fi while charging."
            } finally { mixSaving = false }
        } }
    })

    val document = editor
    val tracks = remember(document) { document?.rows("tracks").orEmpty() }
    val playlists = remember(data) { data.rows("playlists") }
    val libraryList = rememberSaveable(nodeId, tab, saver = LazyListState.Saver) { LazyListState() }
    val editorList = rememberSaveable(nodeId, document?.optLong("id"), saver = LazyListState.Saver) { LazyListState() }
    LazyColumn(Modifier.fillMaxSize(), state = if (document == null) libraryList else editorList,
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp,
        bottom = 24.dp + LocalCompanionDockInset.current), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (document != null) IconButton(onClick = ::closeEditor) { Icon(Icons.Rounded.ArrowBack, "Back to playlists") }
                Text(if (document != null) "Edit playlist" else "Your music", fontSize = 25.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(enabled = !blocked && !loading, onClick = {
                    if (dirty) { reloadAfterDiscard = true; confirmDiscard = true } else reload++
                }) { Icon(Icons.Rounded.Refresh, "Refresh library") }
            }
        }
        if (document == null) item {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Playlists", "Shortcuts", "Offline mixes").forEach { label ->
                    Action(label, Modifier.weight(1f).fillMaxHeight(), primary = tab == label, enabled = !blocked) { tab = label; message = "" }
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Electric) }
        if (message.isNotBlank()) item { Text(message, color = Blue, fontSize = 13.sp) }
        if (statusError.isNotBlank()) item { Text(statusError, color = Muted, fontSize = 12.sp) }
        if (data.optString("notice").isNotBlank() && document == null) item { Text(data.getString("notice"), color = Muted, fontSize = 12.sp) }
        if (document != null) {
            val editable = document.optBoolean("editable", true)
            val isNew = document.optBoolean("_new")
            fun update(next: JSONObject) { editor = next; dirty = true }
            item {
                OutlinedTextField(draftTitle ?: document.optString("title"), { draftTitle = it.take(120); dirty = true },
                    Modifier.fillMaxWidth(), label = { Text("Playlist name") }, singleLine = true, enabled = editable && !blocked)
            }
            if (document.optString("notice").isNotBlank()) item { Text(document.getString("notice"), color = Muted, fontSize = 12.sp) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("Save playlist", Modifier.weight(1f), primary = true,
                        enabled = editable && !blocked && (draftTitle ?: document.optString("title")).isNotBlank()) { run {
                        val payload = operation(if (isNew) MusicToolOperation.CREATE_PLAYLIST else MusicToolOperation.SAVE_PLAYLIST)
                            .put("id", document.getLong("id")).put("title", draftTitle ?: document.getString("title")).put("revision", document.optString("revision"))
                            .apply {
                                if (document.optBoolean("paged")) put("order", JSONArray(tracks.map { it.getInt("position") }))
                                else put("tracks", JSONArray(tracks.map { it.getString("id") }))
                            }
                        editor = request(payload); dirty = false; draftTitle = null; message = "Saved on your watch."; reload++
                    } }
                    if (!isNew) Action("Add music", Modifier.weight(1f), enabled = editable && !blocked && !dirty, onClick = onBrowse)
                }
                if (isNew) Text("Save your playlist, then add songs, albums or playlists from Find music.", color = Muted, fontSize = 12.sp)
                else if (dirty) Text("Save your changes before adding more music.", color = Muted, fontSize = 12.sp)
            }
            if (!isNew && !dirty) item {
                val target = CatalogItem(CatalogKind.PLAYLIST, "local_${document.getLong("id")}", document.getString("title"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("Play on watch", Modifier.weight(1f), enabled = !blocked && tracks.isNotEmpty()) { onPlay(target) }
                    Action("Pin to tile", Modifier.weight(1f), enabled = !blocked) { onPin(target) }
                }
            }
            itemsIndexed(tracks, key = { index, item -> "$index:${item.getString("id")}" }) { index, item ->
                Surface(color = Panel, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.getString("title"), fontWeight = FontWeight.SemiBold)
                        Text(item.optString("subtitle"), color = Muted, fontSize = 12.sp)
                        if (editable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            fun move(to: Int?) {
                                val rows = tracks.toMutableList(); val row = rows.removeAt(index)
                                if (to != null) rows.add(to, row)
                                val changed = JSONObject()
                                document.keys().forEach { key -> if (key != "tracks") changed.put(key, document.get(key)) }
                                update(changed.put("tracks", JSONArray(rows)))
                            }
                            Control(Icons.Rounded.ArrowUpward, "Move ${item.getString("title")} earlier", { move(index - 1) }, enabled = !blocked && index > 0)
                            Control(Icons.Rounded.ArrowDownward, "Move ${item.getString("title")} later", { move(index + 1) }, enabled = !blocked && index < document.rows("tracks").lastIndex)
                            Control(Icons.Rounded.Close, "Remove ${item.getString("title")} from playlist", { move(null) }, enabled = !blocked)
                        }
                    }
                }
            }
            if (!isNew && editable) item { TextButton(enabled = !blocked, onClick = { message = ""; confirmDelete = document }) { Text("Delete playlist", color = MaterialTheme.colorScheme.error) } }
        } else when (tab) {
            "Playlists" -> {
                item { Text("Local playlists live on your watch and work without an account.", color = Muted, fontSize = 13.sp) }
                item { Action("New playlist", Modifier.fillMaxWidth(), primary = true, enabled = !blocked && nodeId.isNotBlank()) {
                    editor = JSONObject().put("id", System.currentTimeMillis() * 4096 + kotlin.random.Random.nextInt(4096))
                        .put("title", "").put("tracks", JSONArray()).put("revision", "").put("_new", true); dirty = false
                } }
                itemsIndexed(playlists, key = { _, row -> row.getLong("id") }) { _, row ->
                    val music = CatalogItem.fromJson(row.getJSONObject("item"))
                    Action(music.title + " · " + music.subtitle, Modifier.fillMaxWidth(), enabled = !blocked) { run {
                        editor = request(operation(MusicToolOperation.PLAYLIST).put("id", row.getLong("id"))); dirty = false
                    } }
                }
                if (!loading && data.rows("playlists").isEmpty()) item { Text("Create a playlist, then add music from search or a shared link.", color = Muted) }
            }
            "Shortcuts" -> {
                item { Text("Add the Music shortcuts tile on your watch. Pin a song, album, playlist or offline mix from its menu.", color = Muted, fontSize = 13.sp) }
                itemsIndexed(data.rows("shortcuts")) { _, row ->
                    val target = row.optJSONObject("item")?.let(CatalogItem::fromJson)
                    Surface(color = Panel, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Slot ${row.getInt("slot") + 1}", color = Blue, fontSize = 11.sp)
                                Text(target?.title ?: "Choose music in Find music", fontWeight = FontWeight.SemiBold)
                            }
                            if (target != null) IconButton(enabled = !blocked, onClick = { run {
                                request(operation(MusicToolOperation.SET_SHORTCUT).put("slot", row.getInt("slot"))); reload++
                            } }) { Icon(Icons.Rounded.Close, "Clear shortcut ${row.getInt("slot") + 1}") }
                        }
                    }
                }
                item { Action("Find music to pin", Modifier.fillMaxWidth(), enabled = !blocked, onClick = onBrowse) }
            }
            "Offline mixes" -> {
                item { Text("Pick artists and a listening length. Mixes rotate daily on Wi-Fi while charging. A new selection replaces the old one once its files are ready. Your watch’s download budget and settings apply.", color = Muted, fontSize = 13.sp) }
                item { Action("New offline mix", Modifier.fillMaxWidth(), primary = true, enabled = !blocked && nodeId.isNotBlank()) {
                    message = ""
                    mixEditor = JSONObject().put("id", UUID.randomUUID().toString().replace("-", "")).put("title", "")
                        .put("artists", "").put("minutes", 60).put("budgetMb", 0).put("revision", "").toString()
                } }
                itemsIndexed(data.rows("mixes")) { _, mix ->
                    Surface(color = Panel, shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(mix.getString("title"), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(mix.getString("artists"), color = Muted, fontSize = 12.sp)
                            Text("${mix.getInt("ready")} / ${mix.getInt("total")} ready · ${mix.getInt("minutes")} min target", color = Electric, fontSize = 12.sp)
                            if (mix.optBoolean("canPlay")) Text("${mix.optInt("seconds") / 60} min available", color = Muted, fontSize = 12.sp)
                            Text(mix.getString("message"), color = Muted, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Action("Play ready music", Modifier.weight(1f), primary = true, enabled = !blocked && mix.optBoolean("canPlay")) { onPlay(CatalogItem.fromJson(mix.getJSONObject("item"))) }
                                Action("Pin to tile", Modifier.weight(1f), enabled = !blocked) { onPin(CatalogItem.fromJson(mix.getJSONObject("item"))) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(enabled = !blocked, onClick = { message = ""; mixEditor = mix.toString() }) { Text("Edit") }
                                TextButton(enabled = !blocked, onClick = { run { request(operation(MusicToolOperation.REFRESH_MIX).put("id", mix.getString("id"))); reload++ } }) { Text("Refresh") }
                                TextButton(enabled = !blocked, onClick = { message = ""; confirmDelete = mix }) { Text("Remove", color = Muted) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MixDialog(initial: JSONObject, busy: Boolean, error: String, onDismiss: () -> Unit, onSave: (JSONObject) -> Unit) {
    var title by rememberSaveable(initial.getString("id")) { mutableStateOf(initial.optString("title")) }
    var artists by rememberSaveable(initial.getString("id")) { mutableStateOf(initial.optString("artists")) }
    var minutes by rememberSaveable(initial.getString("id")) { mutableIntStateOf(initial.optInt("minutes", 60)) }
    var budget by rememberSaveable(initial.getString("id")) { mutableIntStateOf(initial.optInt("budgetMb", 0)) }
    var showBudget by rememberSaveable(initial.getString("id")) { mutableStateOf(false) }
    val artistNames = artists.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
    val validArtists = artistNames.size in 1..3 && artistNames.all { it.length <= 80 }
    CompanionDialog(onDismissRequest = onDismiss, dismissible = !busy, scrollable = false,
        title = { Text("Offline artist mix") }, text = {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Build a mix from up to three artists and save it on your watch.", color = Muted, fontSize = 13.sp)
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            OutlinedTextField(title, { title = it.take(80) }, enabled = !busy, label = { Text("Mix name") }, singleLine = true,
                shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(artists, { artists = it.take(244) }, enabled = !busy, label = { Text("Artists") }, maxLines = 3,
                supportingText = { Text("Separate artist names with commas.") }, isError = artists.isNotBlank() && !validArtists,
                shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth())
            Text("Mix length", fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(30, 60, 90).forEach { value ->
                val selected = value == minutes
                Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .background(if (selected) Electric.copy(alpha = .12f) else Ink)
                    .border(1.dp, if (selected) Electric else MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                    .selectable(selected, enabled = !busy, role = Role.RadioButton, onClick = { minutes = value })
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text("$value min", color = if (selected) Electric else Muted, fontSize = 13.sp)
                }
            } }
            Row(Modifier.fillMaxWidth().clickable(enabled = !busy, role = Role.Button) {
                focus.clearFocus(force = true)
                keyboard?.hide()
                showBudget = !showBudget
            }.heightIn(min = 48.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Storage budget", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(if (budget == 0) "No limit" else "$budget MB", color = Electric, fontSize = 13.sp)
                Icon(if (showBudget) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if (showBudget) "Hide storage choices" else "Show storage choices", tint = Muted, modifier = Modifier.size(18.dp))
            }
            if (showBudget) Column(Modifier.selectableGroup()) {
                listOf(0, 64, 128, 256).forEach { value -> SettingsChoice(if (value == 0) "No limit" else "$value MB", selected = value == budget, enabled = !busy) {
                    budget = value; showBudget = false
                } }
                Text("An optional cap can make the mix shorter. Free-space protection always applies.", color = Muted, fontSize = 12.sp)
            }
        }
    }, confirmButton = { Action(if (busy) "Saving…" else "Save mix", primary = true, enabled = !busy && title.isNotBlank() && validArtists, onClick = {
        onSave(JSONObject(initial.toString()).put("title", title).put("artists", artists).put("minutes", minutes).put("budgetMb", budget))
    }) }, dismissButton = { Action("Cancel", enabled = !busy, onClick = onDismiss) })
}

@Composable
internal fun MusicTargetDialog(item: CatalogItem, shortcut: Boolean, nodeId: String, busy: Boolean,
    request: suspend (JSONObject) -> JSONObject, onDismiss: () -> Unit) {
    var rows by remember(item, shortcut, nodeId) { mutableStateOf(emptyList<JSONObject>()) }
    var error by remember(item, shortcut, nodeId) { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var pending by remember(item, shortcut, nodeId) { mutableStateOf(false) }
    val currentNode by rememberUpdatedState(nodeId)
    val scope = rememberCoroutineScope()
    var preview by remember(item, shortcut, nodeId, refresh) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(item, shortcut, nodeId, refresh) {
        loading = true
        try {
            val response = request(operation(if (shortcut) MusicToolOperation.SHORTCUTS else MusicToolOperation.PLAYLISTS))
            rows = response.rows(if (shortcut) "shortcuts" else "playlists")
            if (!shortcut && response.optBoolean("copyPreview") && item.kind == CatalogKind.PLAYLIST && rows.any { it.optBoolean("editable") }) {
                preview = request(operation(MusicToolOperation.PREVIEW_PLAYLIST_ADD).put("item", item.toJson()))
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Couldn’t load your watch." }
        finally { loading = false }
    }
    CompanionDialog(onDismissRequest = { if (!pending) onDismiss() }, dismissible = !pending, scrollable = false,
        title = { Text(if (shortcut) "Pin to tile" else "Add to playlist") }, text = {
        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(item.title, color = Muted) }
            preview?.let { snapshot ->
                item {
                    val count = snapshot.getInt("count")
                    val partial = snapshot.getBoolean("partial")
                    val prompt = when {
                        partial && count == 1 -> "Only one song loaded. Choose a playlist to add just that song."
                        partial -> "Copy $count loaded songs? Choose a playlist to add only the songs that loaded."
                        count == 1 -> "Choose a playlist to add this song."
                        else -> "Choose a playlist to add all $count songs in order."
                    }
                    Text(prompt, color = Electric)
                }
            }
            if (pending) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Electric) }
            if (error.isNotBlank()) item { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClick = { error = ""; refresh++ }) { Text("Retry") } }
            if (loading) item { Text(if (shortcut) "Loading slots…" else "Loading playlists…") }
            if (!loading && rows.none { shortcut || it.optBoolean("editable") } && error.isBlank()) item {
                Text(if (shortcut) "No slots available. Refresh to try again." else "Create a local playlist in Library first.")
            }
            itemsIndexed(rows.filter { shortcut || it.optBoolean("editable") }) { _, row ->
                val target = row.optJSONObject("item")?.let(CatalogItem::fromJson)
                Action(if (shortcut) "${row.getInt("slot") + 1} · ${target?.title ?: "Empty slot"}" else target?.title.orEmpty(), Modifier.fillMaxWidth(), enabled = !busy && !pending && !loading && error.isBlank()) {
                    if (pending || busy) return@Action
                    val requestedNode = nodeId
                    pending = true
                    scope.launch {
                        try {
                            check(currentNode == requestedNode) { "The selected watch changed. Close this dialog and try again." }
                            val payload = if (shortcut) operation(MusicToolOperation.SET_SHORTCUT).put("slot", row.getInt("slot")).put("item", item.toJson())
                                else operation(MusicToolOperation.ADD_TO_PLAYLIST).put("id", row.getLong("id")).put("revision", row.getString("revision")).put("item", item.toJson())
                            preview?.let { payload.put("sourceRevision", it.getString("sourceRevision")) }
                            request(payload)
                            if (currentNode == requestedNode) onDismiss()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: "Couldn’t save. Refresh before trying again." }
                        finally { pending = false }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(enabled = !pending, onClick = onDismiss) { Text("Close") } })
}
