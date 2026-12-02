package com.maxrave.simpmusic.wear.ui.screens

import android.content.Context
import android.os.StatFs
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.ui.components.WearEmptyState
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearLoadingState
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import java.util.Locale

@Composable
fun DownloadsScreen(
    mediaPlayerHandler: MediaPlayerHandler,
    onBack: () -> Unit,
    openNowPlaying: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val songRepository: SongRepository = remember { GlobalContext.get().get() }
    val cacheRepository: CacheRepository = remember { GlobalContext.get().get() }
    val downloadHandler: DownloadHandler = remember { GlobalContext.get().get() }
    val downloaded by songRepository.getDownloadedSongs().collectAsStateWithLifecycle(initialValue = null)
    val downloading by songRepository.getDownloadingSongs().collectAsStateWithLifecycle(initialValue = null)
    val preparing by songRepository.getPreparingSongs().collectAsStateWithLifecycle(initialValue = emptyList())
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    var selectedSong by remember { mutableStateOf<SongEntity?>(null) }
    var showOfflinePlaylists by rememberSaveable { mutableStateOf(false) }
    var showDownloadSettings by rememberSaveable { mutableStateOf(false) }
    var collectionDetails by rememberSaveable { mutableStateOf("") }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var storage by remember { mutableStateOf(context.readStorageSnapshot()) }
    var downloadCacheBytes by remember { mutableLongStateOf(0L) }

    val active = (preparing + downloading.orEmpty()).distinctBy { it.videoId }
    val finished = downloaded.orEmpty().distinctBy { it.videoId }
    val allKnownSongs = (active + finished).distinctBy { it.videoId }

    if (showDownloadSettings) { WatchDownloadSettings { showDownloadSettings = false }; return }
    if (collectionDetails.isNotBlank()) { DownloadCollectionScreen(collectionDetails) { collectionDetails = "" }; return }
    if (showOfflinePlaylists) {
        OfflinePlaylistsScreen(mediaPlayerHandler, { showOfflinePlaylists = false }, openNowPlaying)
        return
    }

    LaunchedEffect(active.size, finished.size, refreshNonce) {
        storage = context.readStorageSnapshot()
        downloadCacheBytes = cacheRepository.getCacheSize(Config.DOWNLOAD_CACHE)
    }

    val selected = selectedSong
    if (selected != null) {
        SongDetailsScreen(
            track = selected.toTrack(),
            mediaPlayerHandler = mediaPlayerHandler,
            onBack = { selectedSong = null },
            onPlayRequested = {
                mediaPlayerHandler.loadMediaItem(
                    anyTrack = selected.toTrack(),
                    type = com.maxrave.common.Config.SONG_CLICK,
                    index = null,
                )
            },
            onOpenNowPlaying = openNowPlaying,
        )
        return
    }

    val offlineStore = remember { com.maxrave.simpmusic.wear.offline.OfflineQueue(context.applicationContext) }
    var offlineSettingsNonce by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val offline by androidx.compose.runtime.produceState<com.maxrave.common.WatchOfflinePack?>(null, downloadHandler, lifecycleOwner, offlineSettingsNonce) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
        while (true) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { offlineStore.status(downloadHandler) }
            kotlinx.coroutines.delay(5_000)
        }
        }
    }

    val lowStorage = storage.freeBytes in 1 until LOW_STORAGE_THRESHOLD_BYTES

    WearList(state = listState) {
        item { WearScreenHeader("Downloads", onBack = onBack) }
        item { androidx.wear.compose.material3.TextButton(onClick = { collectionDetails = "files" }, modifier = Modifier.fillMaxWidth()) { Text("All download files") } }
        item { androidx.wear.compose.material3.OutlinedButton(onClick = { showDownloadSettings = true }, modifier = Modifier.fillMaxWidth()) { Text("Download settings") } }
        item { androidx.wear.compose.material3.OutlinedButton(onClick = { scope.launch {
            try { com.maxrave.simpmusic.wear.offline.OfflineLibrary(context).play(mediaPlayerHandler, shuffle = true); openNowPlaying() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { Toast.makeText(context, e.message ?: "No downloaded music yet.", Toast.LENGTH_SHORT).show() }
        } }, modifier = Modifier.fillMaxWidth()) { Text("Shuffle downloads") } }

        item { androidx.wear.compose.material3.OutlinedButton(onClick = { showOfflinePlaylists = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Offline playlists")
        } }
        if (offline?.total?.let { it > 0 } == true) item {
            androidx.wear.compose.material3.OutlinedButton(onClick = { collectionDetails = "queue" }, modifier = Modifier.fillMaxWidth()) { Text("Saved queue tracks") }
        }
        offline?.let { pack -> item {
            com.maxrave.simpmusic.wear.ui.components.OfflineQueueCard(pack,
                onPlay = { scope.launch {
                    try { offlineStore.play(mediaPlayerHandler); openNowPlaying() }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Toast.makeText(context, "Offline tracks are not ready yet.", Toast.LENGTH_SHORT).show() }
                } },
                onRetry = { scope.launch {
                    try { offlineStore.retry(offlineStore.chargingOnly()) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Toast.makeText(context, "Couldn’t schedule downloads. Try again.", Toast.LENGTH_SHORT).show() }
                } }, onPause = { scope.launch {
                    try { offlineStore.pause(); offlineSettingsNonce++ }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Toast.makeText(context, "Couldn’t pause downloads.", Toast.LENGTH_SHORT).show() }
                } }, onConfigure = { limit, budget -> scope.launch {
                    try { offlineStore.configure(limit, budget); offlineSettingsNonce++ }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Toast.makeText(context, "Couldn’t save queue limits.", Toast.LENGTH_SHORT).show() }
                } }, onRemove = { scope.launch {
                    try { offlineStore.clear(); offlineSettingsNonce++ }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Toast.makeText(context, "Couldn’t stop the offline queue.", Toast.LENGTH_SHORT).show() }
                } })
        } }


        item {
            Text(
                text = "Free ${storage.freeBytes.readableBytes()} / ${storage.totalBytes.readableBytes()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            Text(
                text = "Download cache ${downloadCacheBytes.readableBytes()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (lowStorage) {
            item {
                Text(
                    text = "Low free space. Clear downloads before adding more.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        item {
            FilledTonalButton(
                onClick = {
                    scope.launch {
                        downloadHandler.removeAllDownloads()
                        cacheRepository.clearCache(Config.DOWNLOAD_CACHE)
                        allKnownSongs.forEach { song ->
                            songRepository.updateDownloadState(song.videoId, DownloadState.STATE_NOT_DOWNLOADED)
                        }
                        refreshNonce++
                        Toast.makeText(context, "Downloads cleared", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = allKnownSongs.isNotEmpty(),
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text("Clear all downloads")
            }
        }

        if (downloaded == null && downloading == null) {
            item { WearLoadingState("Loading downloads...") }
            return@WearList
        }

        if (active.isEmpty() && finished.isEmpty()) {
            item {
                WearEmptyState(
                    title = "No downloads yet.",
                    hint = "Use Song details to start downloading tracks.",
                )
            }
            return@WearList
        }

        if (active.isNotEmpty()) {
            item {
                Text(
                    text = "In progress",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(active.size) { index ->
                val song = active[index]
                SongRow(
                    title = song.title,
                    artist = song.artistName?.joinToString().orEmpty(),
                    subtitle = "Downloading...",
                    onClick = { selectedSong = song },
                )
            }
        }

        if (finished.isNotEmpty()) {
            item {
                Text(
                    text = "Downloaded",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(finished.size) { index ->
                val song = finished[index]
                SongRow(
                    title = song.title,
                    artist = song.artistName?.joinToString().orEmpty(),
                    subtitle = "Available offline",
                    onClick = { selectedSong = song },
                )
            }
        }
    }
}

private data class StorageSnapshot(
    val totalBytes: Long,
    val freeBytes: Long,
)

private fun Context.readStorageSnapshot(): StorageSnapshot {
    val statFs = StatFs(filesDir.absolutePath)
    val total = statFs.totalBytes.coerceAtLeast(0L)
    val free = statFs.availableBytes.coerceAtLeast(0L)
    return StorageSnapshot(totalBytes = total, freeBytes = free)
}

private fun Long.readableBytes(): String {
    if (this <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        this >= gb.toLong() -> String.format(Locale.US, "%.1f GB", this / gb)
        this >= mb.toLong() -> String.format(Locale.US, "%.1f MB", this / mb)
        this >= kb.toLong() -> String.format(Locale.US, "%.1f KB", this / kb)
        else -> "$this B"
    }
}

private const val LOW_STORAGE_THRESHOLD_BYTES = 512L * 1024L * 1024L

@Composable
private fun SongRow(
    title: String,
    artist: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                    shape = RoundedCornerShape(16.dp),
                ).border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(16.dp),
                ).padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (artist.isNotBlank()) {
            Text(
                text = artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
