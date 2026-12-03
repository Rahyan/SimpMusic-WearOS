package com.maxrave.simpmusic.wear.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.*
import coil3.compose.AsyncImage
import com.maxrave.common.*
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import com.maxrave.simpmusic.wear.wearable.WatchCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AlternativeVersionsScreen(
    handler: MediaPlayerHandler,
    onBusyChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val now = handler.nowPlayingState.collectAsState().value
    val id = now.mediaItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
    val title = now.songEntity?.title ?: now.track?.title ?: now.mediaItem.metadata.title.orEmpty()
    val artist = now.songEntity?.artistName?.joinToString()
        ?: now.track?.artists?.joinToString { it.name }
        ?: now.mediaItem.metadata.artist.orEmpty()
    val original = remember(id, title, artist) { CatalogItem(CatalogKind.SONG, id, title, artist) }
    val catalog = remember(context) { WatchCatalog(context.applicationContext) }
    var refresh by remember(original) { mutableIntStateOf(0) }
    // A cancelled request must finish against its own state, not the next retry.
    var versions by remember(original, refresh) { mutableStateOf(emptyList<CatalogItem>()) }
    var selected by remember(original, refresh) { mutableStateOf<CatalogItem?>(null) }
    var error by remember(original, refresh) { mutableStateOf("") }
    var searchLoading by remember(original, refresh) { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    val busyChanged by rememberUpdatedState(onBusyChanged)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val goBack: () -> Unit = {
        if (!saving) {
            error = ""
            if (selected != null) selected = null else onDismiss()
        }
    }
    BackHandler { goBack() }
    DisposableEffect(Unit) { onDispose { saving = false; busyChanged(false) } }
    LaunchedEffect(original, selected, refresh) { list.scrollToItem(0) }
    LaunchedEffect(original, refresh) {
        try { versions = catalog.browse("watch_versions", CatalogRequest(CatalogOperation.ALTERNATIVES, item = original)).items }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Couldn’t find other recordings. Check the connection and retry." }
        finally { searchLoading = false }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        WearList(state = list) {
            item { WearScreenHeader(
                if (selected != null) "Use this version?" else "Other versions",
                subtitle = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() },
                onBack = if (saving) null else goBack,
            ) }
            if (searchLoading || saving) item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (saving) "Applying recording…" else "Finding recordings…", style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
            val choice = selected
            if (choice != null) {
                item {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (choice.artwork.isNotBlank()) {
                            AsyncImage(choice.artwork, null, modifier = Modifier.size(54.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                        }
                        Text(choice.title, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                        Text(choice.subtitle, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    }
                }
                item { Text("Other queued music stays in place.", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                item { Button(enabled = !searchLoading && !saving, onClick = {
                    if (!saving) {
                        error = ""; saving = true; busyChanged(true)
                        scope.launch {
                            var applied = false
                            try { catalog.command(choice, CatalogCommand.USE_VERSION); applied = true }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { error = failure.message ?: "Couldn’t use this version. Refresh the player." }
                            finally { saving = false; busyChanged(false) }
                            if (applied) onDismiss()
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (saving) "Applying…" else "Use this version", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                } }
            } else {
                if (!searchLoading && !saving && error.isBlank() && versions.isEmpty()) item { Text("No matching recordings found.", style = MaterialTheme.typography.bodySmall) }
                items(versions.size) { index ->
                    val item = versions[index]
                    FilledTonalButton(onClick = { error = ""; selected = item }, enabled = !searchLoading && !saving, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (item.artwork.isNotBlank()) AsyncImage(item.artwork, null,
                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                            Column(Modifier.weight(1f)) {
                                Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                item { FilledTonalButton(onClick = { error = ""; refresh++ }, enabled = !searchLoading && !saving,
                    modifier = Modifier.fillMaxWidth()) {
                    Text("Search again", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1)
                } }
            }
        }
        TimeText()
    }
}
