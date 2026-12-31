package com.maxrave.simpmusic.companion

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.maxrave.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    alternatives: CatalogItem? = null,
    onAlternativesHandled: () -> Unit = {},
    onAddToPlaylist: ((CatalogItem) -> Unit)? = null,
    onPin: ((CatalogItem) -> Unit)? = null,
    contentRevision: Long = 0,
    deviceName: String = "watch",
    downloadLabel: String? = "Download",
) {
    var query by rememberSaveable { mutableStateOf("") }
    var kindName by rememberSaveable { mutableStateOf(CatalogKind.SONG.name) }
    var route by rememberSaveable { mutableStateOf(CatalogRequest(CatalogOperation.HOME).toJson().toString()) }
    var refresh by remember { mutableIntStateOf(0) }
    var history by rememberSaveable { mutableStateOf(listOf<String>()) }
    val loadIdentity = remember(nodeId, route, refresh, contentRevision) { Any() }
    val currentIdentity by rememberUpdatedState(loadIdentity)
    var page by remember(loadIdentity) { mutableStateOf<CatalogPage?>(null) }
    var loading by remember(loadIdentity) { mutableStateOf(nodeId.isNotBlank()) }
    var paging by remember(loadIdentity) { mutableStateOf(false) }
    var error by remember(loadIdentity) { mutableStateOf("") }
    var sharedLinkError by rememberSaveable { mutableStateOf("") }
    var pagingError by remember(loadIdentity) { mutableStateOf("") }
    var pagingJob by remember(loadIdentity) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val requestRoute = route
    val requestRefresh = refresh
    val request = remember(route) { CatalogRequest.fromJson(JSONObject(route)) }
    val activeKind = if (request.operation in setOf(CatalogOperation.SEARCH, CatalogOperation.LIBRARY)) request.kind else CatalogKind.valueOf(kindName)
    val cache = remember(nodeId, contentRevision) { CatalogResponseCache(SystemClock::elapsedRealtime) }
    val currentNode by rememberUpdatedState(nodeId)
    val details = request.operation == CatalogOperation.OPEN || request.operation == CatalogOperation.ALTERNATIVES

    fun refreshResults() { cache.remove(route); refresh++ }

    fun navigate(next: CatalogRequest) {
        val nextRoute = next.toJson().toString()
        if (route == nextRoute) { refreshResults(); return }
        history = (history + route).takeLast(12)
        route = nextRoute
    }
    fun goBack() {
        route = history.lastOrNull() ?: CatalogRequest(CatalogOperation.HOME).toJson().toString()
        history = history.dropLast(1)
    }
    fun search() {
        if (query.isBlank() || loading || paging || busy || nodeId.isBlank()) return
        keyboard?.hide()
        sharedLinkError = ""
        try { navigate(musicInputRequest(query, activeKind)) }
        catch (invalid: IllegalArgumentException) { sharedLinkError = invalid.message.orEmpty() }
    }
    BackHandler(history.isNotEmpty() || request.operation == CatalogOperation.OPEN) {
        goBack()
    }
    LaunchedEffect(sharedItem, shareError) {
        if (sharedItem != null) {
            sharedLinkError = ""
            navigate(CatalogRequest(CatalogOperation.OPEN, item = sharedItem))
            onShareHandled()
        } else if (shareError.isNotBlank()) {
            sharedLinkError = shareError
            route = CatalogRequest(CatalogOperation.HOME).toJson().toString()
            history = emptyList()
            onShareHandled()
        }
    }
    LaunchedEffect(alternatives) {
        alternatives?.let { navigate(CatalogRequest(CatalogOperation.ALTERNATIVES, item = it)); onAlternativesHandled() }
    }
    DisposableEffect(loadIdentity) {
        onDispose { pagingJob?.cancel() }
    }
    LaunchedEffect(loadIdentity) {
        val expectedIdentity = loadIdentity
        val expectedRoute = requestRoute
        val expectedRefresh = requestRefresh
        val expectedNode = nodeId
        val requestCache = cache
        fun ownsRequest() = currentIdentity === expectedIdentity && route == expectedRoute &&
            refresh == expectedRefresh && currentNode == expectedNode
        try {
            if (!ownsRequest()) return@LaunchedEffect
            // A drag can cancel a suspending scroll. The catalogue load must survive it.
            listState.requestScrollToItem(0)
            if (expectedNode.isBlank()) return@LaunchedEffect
            val cached = requestCache[expectedRoute]
            val result = cached ?: load(request)
            // Legacy repository code can swallow cancellation and return an error or late result.
            currentCoroutineContext().ensureActive()
            if (ownsRequest()) {
                if (cached == null) requestCache[expectedRoute] = result
                page = result
                error = ""
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (ownsRequest()) error = failure.message?.takeIf { it.isNotBlank() } ?: "Couldn’t load music. Try again."
        } finally { if (ownsRequest()) loading = false }
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 18.dp + LocalCompanionDockInset.current), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (history.isNotEmpty() || details) IconButton(onClick = ::goBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to results")
                }
                Column(Modifier.weight(1f)) {
                    Text(if (request.operation == CatalogOperation.ALTERNATIVES) "Find another version" else if (details) "On your $deviceName" else "Find your next track.", fontWeight = FontWeight.Bold, fontSize = 24.sp, letterSpacing = (-0.6).sp)
                    Text(if (nodeId.isBlank()) "Music for your $deviceName" else "Listening on $watchName", color = Muted, fontSize = 12.sp)
                }
                IconButton(onClick = ::refreshResults, enabled = nodeId.isNotBlank() && !loading && !paging && !busy) {
                    Icon(Icons.Rounded.Refresh, "Refresh music")
                }
            }
        }
        if (!details) item {
            OutlinedTextField(query, { query = it.take(MAX_MUSIC_INPUT_LENGTH) }, Modifier.fillMaxWidth(),
                placeholder = { Text("Search music or paste a link") }, singleLine = true, shape = RoundedCornerShape(12.dp),
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { IconButton(onClick = ::search, enabled = query.isNotBlank() && !loading && !paging && !busy && nodeId.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Search music")
                } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
        }
        if (!details) item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogKind.entries.forEach { kind -> CatalogFilter(kind.label(), kind == activeKind, !loading && !paging && !busy) {
                    kindName = kind.name
                    if (request.operation == CatalogOperation.SEARCH) {
                        navigate(CatalogRequest(CatalogOperation.SEARCH, request.query, kind))
                    } else if (request.operation == CatalogOperation.LIBRARY) {
                        navigate(CatalogRequest(CatalogOperation.LIBRARY, kind = kind))
                    }
                } }
            }
        }
        if (!details) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action("Discover", Modifier.weight(1f), primary = request.operation == CatalogOperation.HOME, enabled = !loading && !paging && !busy) {
                    navigate(CatalogRequest(CatalogOperation.HOME)); history = emptyList()
                }
                Action(if (deviceName == "phone") "Phone library" else "Watch library", Modifier.weight(1f), primary = request.operation == CatalogOperation.LIBRARY, enabled = !loading && !paging && !busy) {
                    navigate(CatalogRequest(CatalogOperation.LIBRARY, kind = activeKind)); history = emptyList()
                }
            }
        }
        if (sharedLinkError.isNotBlank()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sharedLinkError, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                IconButton(onClick = { sharedLinkError = "" }) { Icon(Icons.Rounded.Close, "Dismiss link error") }
            }
        }
        if (nodeId.isBlank()) item {
            DiscoveryMessage("Bring your watch online.", "Connect your watch to browse its catalogue and account. Shared links stay here until you’re ready.")
        }
        if (loading) item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Electric, strokeWidth = 2.dp)
                Text("Loading on your $deviceName…", color = Muted)
            }
        }
        if (error.isNotBlank()) item {
            DiscoveryMessage("Couldn’t load music", error)
            Action("Try again", Modifier.fillMaxWidth(), enabled = nodeId.isNotBlank()) { refreshResults() }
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
                            if (source.kind != CatalogKind.ARTIST && request.operation != CatalogOperation.ALTERNATIVES) {
                                Action(if (source.replaces.isNotBlank()) "Use this version" else "Play on $deviceName", Modifier.fillMaxWidth(), primary = true, enabled = !busy) {
                                    onCommand(source, if (source.replaces.isNotBlank()) CatalogCommand.USE_VERSION else CatalogCommand.PLAY)
                                }
                                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Action("Add to queue", Modifier.weight(1f).fillMaxHeight(), enabled = !busy, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { onCommand(source, CatalogCommand.QUEUE) }
                                    val savedOnly = source.kind == CatalogKind.PLAYLIST &&
                                        (source.id == SHUFFLE_DOWNLOADS_ID || source.id == "queue")
                                    if (!savedOnly && downloadLabel != null && (nodeId != "phone" || source.canDownloadFromPhone())) {
                                        Action(downloadLabel, Modifier.weight(1f).fillMaxHeight(), enabled = !busy, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { onCommand(source, CatalogCommand.DOWNLOAD) }
                                    }
                                }
                                if (onAddToPlaylist != null || onPin != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (onAddToPlaylist != null) Action("Add to playlist", Modifier.weight(1f), enabled = !busy) { onAddToPlaylist(source) }
                                    if (onPin != null) Action("Pin to tile", Modifier.weight(1f), enabled = !busy) { onPin(source) }
                                }
                            }
                        }
                    }
                } else Text(result.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (result.notice.isNotBlank()) Text(result.notice, Modifier.padding(top = 10.dp), color = Muted, fontSize = 12.sp)
            }
            if (result.items.isEmpty()) item {
                DiscoveryMessage("Nothing here yet", if (request.operation == CatalogOperation.LIBRARY)
                    "Your $deviceName’s saved music appears here. Try another category or search for music above."
                    else "Try another search or refresh your recommendations.")
            }
            val rows = if (request.operation == CatalogOperation.OPEN && result.source?.kind == CatalogKind.SONG) emptyList() else result.items
            itemsIndexed(rows, key = { index, item -> "${item.kind}:${item.id}:$index" }) { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (item.section.isNotBlank() && (index == 0 || rows[index - 1].section != item.section))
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
                if (pagingError.isNotBlank()) {
                    Text(pagingError, Modifier.padding(bottom = 12.dp), color = MaterialTheme.colorScheme.error)
                    Action("Refresh results", Modifier.fillMaxWidth(), enabled = !loading && !paging && !busy, onClick = ::refreshResults)
                    Spacer(Modifier.height(10.dp))
                }
                Action(if (paging) "Loading more…" else "Load more", Modifier.fillMaxWidth(), enabled = !paging && !loading && !busy) {
                    if (paging || loading || busy) return@Action
                    val expectedIdentity = loadIdentity
                    val expectedRoute = requestRoute
                    val expectedRefresh = requestRefresh
                    val expectedNode = nodeId
                    val requestCache = cache
                    fun ownsRequest() = currentIdentity === expectedIdentity && route == expectedRoute &&
                        refresh == expectedRefresh && currentNode == expectedNode
                    if (!ownsRequest()) return@Action
                    paging = true
                    pagingError = ""
                    pagingJob = scope.launch {
                        try {
                            val next = load(CatalogRequest(CatalogOperation.PAGE, cursor = result.cursor, offset = result.nextOffset))
                            currentCoroutineContext().ensureActive()
                            if (ownsRequest()) {
                                page = next.copy(items = result.items + next.items).also { requestCache[expectedRoute] = it }
                            }
                        } catch (cancelled: CancellationException) { throw cancelled
                        } catch (failure: Exception) {
                            currentCoroutineContext().ensureActive()
                            if (ownsRequest())
                                pagingError = failure.message?.takeIf { it.isNotBlank() } ?: "Couldn’t load more music. Try again or refresh these results."
                        } finally { if (ownsRequest()) paging = false }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogFilter(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Surface(color = if (selected) Electric else Panel, shape = RoundedCornerShape(8.dp),
        contentColor = (if (selected) MaterialTheme.colorScheme.onPrimary else Muted).copy(alpha = if (enabled) 1f else 0.4f)) {
        Box(Modifier.selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
