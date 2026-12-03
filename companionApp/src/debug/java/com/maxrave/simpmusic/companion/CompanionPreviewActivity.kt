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
import org.json.JSONObject
import org.json.JSONArray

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
            if (intent.getBooleanExtra("library", false)) {
                var feedback by remember { mutableStateOf("Local library preview · no device connection") }
                fun mixes(ready: Boolean) = JSONObject().put("mixes", JSONArray().put(JSONObject()
                    .put("id", "a".repeat(32)).put("title", "After dark").put("artists", "M83").put("minutes", 30)
                    .put("budgetMb", 64).put("revision", "preview").put("ready", if (ready) 1 else 0).put("total", 1)
                    .put("message", if (ready) "Ready to go" else "Preparing music").put("canPlay", ready)
                    .put("item", CatalogItem(CatalogKind.PLAYLIST, "mix_${"a".repeat(32)}", "After dark").toJson())))
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Text(feedback, Modifier.padding(24.dp))
                    Box(Modifier.weight(1f)) {
                        CompanionLibrary("preview-watch", false, request = { payload ->
                            if (payload.optString("operation") == "MIXES") mixes(false) else JSONObject().put("playlists", JSONArray())
                        }, onBrowse = {}, onPlay = { feedback = "Preview: played ${it.title}" }, onPin = {},
                            mixStatus = { delay(250); mixes(true) })
                    }
                }
            } else if (intent.getBooleanExtra("discovery", false)) {
                var colours by remember { mutableStateOf(false) }
                var feedback by remember { mutableStateOf("Local design preview · no device connection") }
                val catalogPages = remember { mutableMapOf<String, CatalogPage>() }
                if (colours) {
                    androidx.activity.compose.BackHandler { colours = false }
                    CompanionAppearanceScreen()
                } else {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = {}) { Text("SimpMusic · Preview") }
                            TextButton(onClick = { colours = true }) { Text("Colours") }
                        }
                        Text(feedback, Modifier.padding(horizontal = 24.dp))
                        CompanionDiscovery("preview-watch", "Galaxy Watch4 Classic", null, "", false,
                            load = { request ->
                                delay(250)
                                if (request.operation == CatalogOperation.PAGE) {
                                    if (intent.getBooleanExtra("fail_page", false)) error("These results expired. Refresh to continue browsing.")
                                    val original = checkNotNull(catalogPages[request.cursor])
                                    val end = minOf(request.offset + 40, original.items.size)
                                    return@CompanionDiscovery original.copy(items = original.items.subList(request.offset, end),
                                        nextOffset = if (end < original.items.size) end else -1)
                                }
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
                                    CatalogOperation.LIBRARY -> when (request.kind) {
                                        CatalogKind.SONG -> tracks; CatalogKind.ALBUM -> listOf(album)
                                        CatalogKind.ARTIST -> listOf(artist); CatalogKind.PLAYLIST -> listOf(playlist)
                                    }
                                    CatalogOperation.OPEN -> when (request.item?.kind) {
                                        CatalogKind.ARTIST -> listOf(album) + tracks.take(6)
                                        CatalogKind.SONG -> listOf(checkNotNull(request.item))
                                        else -> tracks.map { it.copy(section = "") }
                                    }
                                    else -> listOf(album, artist, playlist) + tracks
                                }
                                if (request.query == "error") error("Preview connection failed. Try again.")
                                val visible = if (request.query == "empty") emptyList() else items
                                val cursor = java.util.UUID.randomUUID().toString()
                                val full = CatalogPage(if (request.operation == CatalogOperation.SEARCH) request.query else "Made for your music",
                                    visible, cursor, source = request.item?.copy(artwork = artwork))
                                catalogPages[cursor] = full
                                if (catalogPages.size > 12) catalogPages.remove(catalogPages.keys.first())
                                val end = minOf(40, visible.size)
                                full.copy(items = visible.take(end), nextOffset = if (end < visible.size) end else -1)
                            }, onShareHandled = {}, onCommand = { item, command -> feedback = "Preview: ${command.name.lowercase()} · ${item.title}" })
                    }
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
