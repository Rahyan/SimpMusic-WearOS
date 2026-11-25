package com.maxrave.simpmusic.companion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import com.maxrave.common.WatchPlaybackSnapshot
import com.maxrave.common.WatchQueueTrack
import com.maxrave.simpmusic.companion.bridge.ReceivedWatchPlayback
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.maxrave.common.*
import kotlinx.coroutines.delay

/** Local design fixture. Excluded from release APKs; never connects to a real watch. */
class CompanionPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val art = File(cacheDir, "design-preview.png")
        val bitmap = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888)
        resources.getDrawable(R.drawable.preview_album, theme).apply {
            setBounds(0, 0, 720, 720); draw(Canvas(bitmap))
        }
        art.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val sample = WatchPlaybackSnapshot(
            generatedAt = System.currentTimeMillis(), title = "A moment between everything", artist = "SimpMusic · Design preview",
            artwork = android.net.Uri.fromFile(art).toString(), videoId = "preview",
            isPlaying = true, isBuffering = false, positionMs = 91_000, durationMs = 245_000,
            canNext = true, canPrevious = true, queueRevision = "preview", queueSize = 4, currentIndex = 0,
            queue = listOf("A moment between everything", "Night drive", "Somewhere, slowly", "The other side of morning")
                .mapIndexed { i, title -> WatchQueueTrack(i, "preview-$i", title, "Design preview") }, volume = 5, maxVolume = 10,
            offlinePack = com.maxrave.common.WatchOfflinePack("preview", 12, 8, 1820, true, "Downloads wait for Wi-Fi and charging"),
        )
        setContent { CompanionTheme { Surface(color = Ink) {
            if (intent.getBooleanExtra("discovery", false)) {
                var colours by remember { mutableStateOf(false) }
                var feedback by remember { mutableStateOf("Local design preview · no device connection") }
                if (colours) CompanionAppearanceDialog { colours = false }
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = {}) { Text("SimpMusic · Preview") }
                        TextButton(onClick = { colours = true }) { Text("Colours") }
                    }
                    Text(feedback, Modifier.padding(horizontal = 24.dp))
                    CompanionDiscovery("preview-watch", "Galaxy Watch4 Classic", null, "", false,
                        load = { request ->
                            delay(150)
                            val artwork = android.net.Uri.fromFile(art).toString()
                            val tracks = (1..95).map { i -> CatalogItem(CatalogKind.SONG, "preview" + i.toString().padStart(4, '0'),
                                if (i == 1) "The Format" else "Track $i", "AZ", artwork, if (i <= 40) "For your rotation" else "More music") }
                            val album = CatalogItem(CatalogKind.ALBUM, "MPRE_preview", "The Format", "AZ · Album", artwork)
                            val artist = CatalogItem(CatalogKind.ARTIST, "UC_preview", "AZ", "Artist", artwork)
                            val playlist = CatalogItem(CatalogKind.PLAYLIST, "PL_preview", "In rotation", "Playlist · 95 tracks", artwork)
                            val items = when (request.operation) {
                                CatalogOperation.SEARCH -> when (request.kind) {
                                    CatalogKind.SONG -> tracks; CatalogKind.ALBUM -> listOf(album)
                                    CatalogKind.ARTIST -> listOf(artist); CatalogKind.PLAYLIST -> listOf(playlist)
                                }
                                CatalogOperation.OPEN -> if (request.item?.kind == CatalogKind.ARTIST) listOf(album) + tracks.take(6) else tracks
                                else -> listOf(album, artist, playlist) + tracks
                            }
                            val offset = if (request.operation == CatalogOperation.PAGE) request.offset else 0
                            val end = minOf(offset + 40, items.size)
                            CatalogPage(if (request.operation == CatalogOperation.SEARCH) request.query else "Made for your music",
                                items.subList(offset, end), "preview", if (end < items.size) end else -1,
                                request.item?.copy(artwork = artwork))
                        }, onShareHandled = {}, onCommand = { item, command -> feedback = "Preview: ${command.name.lowercase()} · ${item.title}" })
                }
            } else {
            CompanionDashboard(watches = listOf("Galaxy Watch4 Classic"), selectedWatch = 0, onSelectWatch = {},
                playback = ReceivedWatchPlayback(
                    if (intent.getBooleanExtra("empty", false)) sample.copy(videoId = "", queue = emptyList(), queueSize = 0,
                        isPlaying = false, positionMs = 0, durationMs = 0, canNext = false, canPrevious = false, currentIndex = -1) else sample,
                    PlaybackReceipt(android.os.SystemClock.elapsedRealtime()),
                ),
                busy = false, feedback = "Local design preview · controls do not affect devices",
                onPlaybackAction = {}, hasSession = true, needsLogin = false, loginReason = "", diagnostics = "", response = "", logs = "",
                onRefresh = {}, onLogin = {}, onSync = {}, onClearSession = {}, onRemote = {}, onDiagnostics = {}, onCopy = { _, _ -> },
                onShare = { _, _ -> }, onClearLogs = {})
            }
        } } }
    }
}
