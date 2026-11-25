package com.maxrave.simpmusic.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.maxrave.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun CompanionDiscovery(
    nodeId: String,
    watchName: String,
    sharedItem: CatalogItem?,
    shareError: String,
    busy: Boolean,
    load: suspend (CatalogRequest) -> CatalogPage,
    onShareHandled: () -> Unit,
    onCommand: (CatalogItem, CatalogCommand) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var kindName by rememberSaveable { mutableStateOf(CatalogKind.SONG.name) }
    var route by rememberSaveable { mutableStateOf(CatalogRequest(CatalogOperation.HOME).toJson().toString()) }
    var refresh by remember { mutableIntStateOf(0) }
    val history = remember { mutableStateListOf<String>() }
    var page by remember { mutableStateOf<CatalogPage?>(null) }
    var loading by remember { mutableStateOf(false) }
    var paging by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val request = remember(route) { CatalogRequest.fromJson(JSONObject(route)) }
    val activeKind = if (request.operation in setOf(CatalogOperation.SEARCH, CatalogOperation.LIBRARY)) request.kind else CatalogKind.valueOf(kindName)
    val cache = remember(nodeId) { LinkedHashMap<String, CatalogPage>() }
    val currentNode by rememberUpdatedState(nodeId)

    fun navigate(next: CatalogRequest) {
        if (history.size == 12) history.removeAt(0)
        history.add(route)
        route = next.toJson().toString()
    }
    fun search() {
        if (query.isBlank() || loading || paging || busy || nodeId.isBlank()) return
        keyboard?.hide()
        val link = parseMusicShareLink(query)
        if (link != null) navigate(CatalogRequest(CatalogOperation.OPEN, item = link))
        else if (query.contains(Regex("https?://", RegexOption.IGNORE_CASE))) error = "Paste a YouTube or YouTube Music song or playlist link."
        else navigate(CatalogRequest(CatalogOperation.SEARCH, query.trim(), activeKind))
    }
    BackHandler(history.isNotEmpty() || request.operation == CatalogOperation.OPEN) {
        route = if (history.isNotEmpty()) history.removeAt(history.lastIndex) else CatalogRequest(CatalogOperation.HOME).toJson().toString()
    }
    LaunchedEffect(sharedItem) {
        sharedItem?.let { navigate(CatalogRequest(CatalogOperation.OPEN, item = it)); onShareHandled() }
    }
    LaunchedEffect(nodeId, route, refresh) {
        generation++
        page = null
        error = ""
        paging = false
        listState.scrollToItem(0)
        if (nodeId.isBlank()) return@LaunchedEffect
        loading = true
        try {
            page = cache[route] ?: load(request).also {
                if (cache.size >= 12) cache.remove(cache.keys.first())
                cache[route] = it
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Couldn’t load music. Try again."
        } finally { loading = false }
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (history.isNotEmpty() || request.operation == CatalogOperation.OPEN) IconButton(onClick = {
                    route = if (history.isNotEmpty()) history.removeAt(history.lastIndex) else CatalogRequest(CatalogOperation.HOME).toJson().toString()
                }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to results")
                }
                Column(Modifier.weight(1f)) {
                    Text("Find your next track.", fontWeight = FontWeight.Bold, fontSize = 24.sp, letterSpacing = (-0.6).sp)
                    Text(if (nodeId.isBlank()) "Music for your watch" else "Listening on $watchName", color = Muted, fontSize = 12.sp)
                }
                IconButton(onClick = { cache.remove(route); refresh++ }, enabled = nodeId.isNotBlank() && !loading && !paging && !busy) {
                    Icon(Icons.Rounded.Refresh, "Refresh music")
                }
            }
        }
        item {
            OutlinedTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(),
                placeholder = { Text("Search music or paste a link") }, singleLine = true, shape = RoundedCornerShape(12.dp),
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { IconButton(onClick = ::search, enabled = query.isNotBlank() && !loading && !paging && !busy && nodeId.isNotBlank()) {
                    Icon(Icons.Rounded.Search, "Search music")
                } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogKind.entries.forEach { kind -> Action(kind.label(), primary = kind == activeKind, enabled = !loading && !paging && !busy) {
                    kindName = kind.name
                    if (request.operation == CatalogOperation.SEARCH) {
                        navigate(CatalogRequest(CatalogOperation.SEARCH, request.query, kind))
                    } else if (request.operation == CatalogOperation.LIBRARY) {
                        navigate(CatalogRequest(CatalogOperation.LIBRARY, kind = kind))
                    }
                } }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("Discover", Modifier.weight(1f), primary = request.operation == CatalogOperation.HOME, enabled = !loading && !paging && !busy) {
                    history.clear(); route = CatalogRequest(CatalogOperation.HOME).toJson().toString()
                }
                Action("Watch library", Modifier.weight(1f), primary = request.operation == CatalogOperation.LIBRARY, enabled = !loading && !paging && !busy) {
                    history.clear(); route = CatalogRequest(CatalogOperation.LIBRARY, kind = activeKind).toJson().toString()
                }
            }
        }
        if (shareError.isNotBlank()) item { Text(shareError, color = MaterialTheme.colorScheme.error) }
        if (nodeId.isBlank()) item {
            DiscoveryMessage("Bring your watch online.", "Connect your watch to browse its catalogue and account. Shared links stay here until you’re ready.")
        }
        if (loading) item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Electric, strokeWidth = 2.dp)
                Text("Loading from your watch…", color = Muted)
            }
        }
        if (error.isNotBlank()) item {
            DiscoveryMessage("Couldn’t load music", error)
            Action("Try again", Modifier.fillMaxWidth(), enabled = nodeId.isNotBlank()) { cache.remove(route); refresh++ }
        }
        page?.let { result ->
            item {
                val source = result.source
                if (source != null) {
                    Surface(color = Panel, shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                MusicArtwork(source, Modifier.size(84.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(source.kind.label().removeSuffix("s").uppercase(), color = Electric, fontSize = 10.sp, letterSpacing = 1.sp)
                                    Text(source.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    if (source.subtitle.isNotBlank()) Text(source.subtitle, color = Muted, fontSize = 12.sp)
                                }
                            }
                            if (source.kind != CatalogKind.ARTIST) {
                                Action("Play on watch", Modifier.fillMaxWidth(), primary = true, enabled = !busy) { onCommand(source, CatalogCommand.PLAY) }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Action("Add to queue", Modifier.weight(1f), enabled = !busy) { onCommand(source, CatalogCommand.QUEUE) }
                                    Action("Download", Modifier.weight(1f), enabled = !busy) { onCommand(source, CatalogCommand.DOWNLOAD) }
                                }
                            }
                        }
                    }
                } else Text(result.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (result.notice.isNotBlank()) Text(result.notice, Modifier.padding(top = 10.dp), color = Muted, fontSize = 12.sp)
            }
            if (result.items.isEmpty()) item {
                DiscoveryMessage("Nothing here yet", if (request.operation == CatalogOperation.LIBRARY)
                    "Your watch’s saved music appears here. Try another category or search for music above."
                    else "Try another search or refresh your recommendations.")
            }
            itemsIndexed(result.items, key = { index, item -> "${item.kind}:${item.id}:$index" }) { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (item.section.isNotBlank() && (index == 0 || result.items[index - 1].section != item.section))
                        Text(item.section, Modifier.padding(top = 8.dp), color = Electric, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Surface(onClick = { navigate(CatalogRequest(CatalogOperation.OPEN, item = item)) }, enabled = !paging && !busy, color = Panel, shape = RoundedCornerShape(12.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            MusicArtwork(item, Modifier.size(54.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.title, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                Text(item.subtitle.ifBlank { item.kind.label() }, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                            }
                            Icon(Icons.Rounded.ChevronRight, "Open ${item.title}", tint = Muted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (result.nextOffset >= 0) item {
                Action(if (paging) "Loading more…" else "Load more", Modifier.fillMaxWidth(), enabled = !paging && !loading) {
                    val expectedRoute = route
                    val expectedNode = nodeId
                    val expectedGeneration = generation
                    paging = true
                    scope.launch {
                        try {
                            val next = load(CatalogRequest(CatalogOperation.PAGE, cursor = result.cursor, offset = result.nextOffset))
                            if (route == expectedRoute && currentNode == expectedNode && generation == expectedGeneration) {
                                page = next.copy(items = result.items + next.items).also { cache[route] = it }
                            }
                        } catch (cancelled: CancellationException) { throw cancelled
                        } catch (failure: Exception) { if (route == expectedRoute && generation == expectedGeneration) error = failure.message.orEmpty()
                        } finally { if (route == expectedRoute && generation == expectedGeneration) paging = false }
                    }
                }
            }
        }
    }
}

private fun CatalogKind.label() = when (this) {
    CatalogKind.SONG -> "Songs"; CatalogKind.ALBUM -> "Albums"; CatalogKind.ARTIST -> "Artists"; CatalogKind.PLAYLIST -> "Playlists"
}

@Composable
private fun MusicArtwork(item: CatalogItem, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(if (item.kind == CatalogKind.ARTIST) Icons.Rounded.Person else Icons.Rounded.MusicNote, null, tint = Blue)
        if (item.artwork.isNotBlank()) AsyncImage(item.artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun DiscoveryMessage(title: String, description: String) {
    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(description, color = Muted, fontSize = 13.sp)
    }
}

@Composable
internal fun CompanionAppearanceDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val matchPhone = rememberMatchPhoneColours()
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Colours") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Choose the colours for your companion.", color = Muted)
            listOf(false to "SimpMusic colours", true to "Match phone colours").forEach { (enabled, label) ->
                Surface(onClick = { appearancePreferences(context).edit().putBoolean(MATCH_PHONE_COLOURS, enabled).apply() },
                    enabled = !enabled || android.os.Build.VERSION.SDK_INT >= 31, color = Panel, shape = RoundedCornerShape(12.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = matchPhone == enabled, onClick = null)
                        Text(label, Modifier.padding(start = 10.dp))
                    }
                }
            }
            Text(if (android.os.Build.VERSION.SDK_INT >= 31) "Match phone colours uses your wallpaper’s palette."
                else "Wallpaper colours require Android 12 or later.", color = Muted, fontSize = 12.sp)
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
