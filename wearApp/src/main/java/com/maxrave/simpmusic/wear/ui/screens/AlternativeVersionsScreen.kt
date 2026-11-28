package com.maxrave.simpmusic.wear.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.*
import com.maxrave.common.*
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import com.maxrave.simpmusic.wear.wearable.WatchCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AlternativeVersionsScreen(handler: MediaPlayerHandler, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val now = handler.nowPlayingState.collectAsState().value
    val id = now.mediaItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
    val catalog = remember(context) { WatchCatalog(context.applicationContext) }
    var versions by remember(id) { mutableStateOf(emptyList<CatalogItem>()) }
    var selected by remember(id) { mutableStateOf<CatalogItem?>(null) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    BackHandler(selected != null) { selected = null }
    LaunchedEffect(id, refresh) {
        loading = true; error = ""
        try { versions = catalog.browse("watch_versions", CatalogRequest(CatalogOperation.ALTERNATIVES,
            item = CatalogItem(CatalogKind.SONG, id, now.mediaItem.metadata.title.orEmpty()))).items }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Couldn’t find other recordings. Check the connection and retry." }
        finally { loading = false }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        WearList {
            item { WearScreenHeader(if (selected != null) "Use this version?" else "Other versions", onBack = { if (selected != null) selected = null else onDismiss() }) }
            if (loading) item { CircularProgressIndicator(Modifier.size(24.dp)) }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
            val choice = selected
            if (choice != null) {
                item { Text(choice.title, style = MaterialTheme.typography.titleSmall) }
                item { Text(choice.subtitle, style = MaterialTheme.typography.bodySmall) }
                item { Text("Other queued music stays in place.", style = MaterialTheme.typography.bodySmall) }
                item { Button(enabled = !loading, onClick = { scope.launch {
                    loading = true
                    try { catalog.command(choice, CatalogCommand.USE_VERSION); onDismiss() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { error = failure.message ?: "Couldn’t use this version. Refresh the player." }
                    finally { loading = false }
                } }, modifier = Modifier.fillMaxWidth()) { Text("Use this version") } }
            } else {
                if (!loading && versions.isEmpty()) item { Text("No matching recordings found.", style = MaterialTheme.typography.bodySmall) }
                items(versions.size) { index ->
                    val item = versions[index]
                    FilledTonalButton(onClick = { selected = item }, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                        Column { Text(item.title, maxLines = 2); Text(item.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
                    }
                }
                item { TextButton(onClick = { refresh++ }, enabled = !loading) { Text("Search again") } }
            }
        }
    }
}
