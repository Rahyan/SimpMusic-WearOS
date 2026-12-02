package com.maxrave.simpmusic.wear.ui.screens

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.*
import coil3.compose.AsyncImage
import com.maxrave.common.*
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.ui.components.*
import com.maxrave.simpmusic.wear.ui.util.formatDurationMs
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/** The watch displays the phone's actual session, never the paused local player's timeline. */
@Composable
fun PhoneRemotePlayerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember { (context.applicationContext as WearSimpMusicApplication).phonePlayer }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val power = remember { context.getSystemService(android.os.PowerManager::class.java) }
    val busy by controller.busy.collectAsStateWithLifecycle()
    var snapshot by remember { mutableStateOf<WatchPlaybackSnapshot?>(null) }
    var receivedAt by remember { mutableLongStateOf(0) }
    var tick by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var error by remember { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf("player") }
    var sheet by rememberSaveable { mutableStateOf("controls") }
    var seekId by remember { mutableStateOf("") }
    var volumeUntil by remember { mutableLongStateOf(0) }
    val commands = remember { Channel<JSONObject>(32) }
    val drawer = rememberSaveable(saver = PlayerDrawerState.Saver) { PlayerDrawerState() }
    val list = rememberLazyListState()
    val fresh = snapshot != null && tick - receivedAt in 0..15_000
    val active = fresh && !busy && snapshot?.videoId?.isNotBlank() == true

    fun accept(value: WatchPlaybackSnapshot) {
        if (value.generatedAt >= (snapshot?.generatedAt ?: 0)) {
            val now = SystemClock.elapsedRealtime()
            snapshot = value
            receivedAt = now
            // A reply can arrive between UI ticks. Keep its receipt time and the
            // displayed clock together so fresh controls never briefly disable.
            tick = now
            error = ""
        }
    }
    fun send(command: String, configure: JSONObject.() -> Unit = {}) {
        if (!active) return
        commands.trySend(JSONObject().put("command", command).put("issuedAt", SystemClock.elapsedRealtime()).apply(configure))
    }
    fun openPhone() { scope.launch {
        try { controller.openPhonePlayer(); Toast.makeText(context, "Check your phone", Toast.LENGTH_SHORT).show() }
        catch (failure: Exception) {
            if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
            error = "Open the companion on your phone, then try again."
        }
    } }
    fun bringBack() { scope.launch {
        try { controller.continueOnWatch() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Couldn’t move playback to the watch." }
    } }
    BackHandler(page != "player") { page = "player" }
    LaunchedEffect(sheet, snapshot?.queueRevision) { list.scrollToItem(0) }
    LaunchedEffect(snapshot?.videoId) { if (page == "seek" && snapshot?.videoId != seekId) page = "player" }
    DisposableEffect(Unit) { onDispose { commands.close() } }
    LaunchedEffect(Unit) {
        for (payload in commands) {
            if (SystemClock.elapsedRealtime() - payload.getLong("issuedAt") > 5_000) continue
            try {
                controller.command(payload)?.let(::accept)
                if (payload.getString("command") in setOf(WearCompanionBridge.REMOTE_VOLUME_STEPS,
                        WearCompanionBridge.REMOTE_VOLUME_UP, WearCompanionBridge.REMOTE_VOLUME_DOWN)) volumeUntil = SystemClock.elapsedRealtime() + 1_500
            } catch (failure: Exception) {
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                error = failure.message ?: "The phone didn’t confirm this control."
            }
        }
    }
    LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        launch { while (true) { if (power.isInteractive) tick = SystemClock.elapsedRealtime(); delay(if (power.isInteractive) 250 else 2_000) } }
        while (true) {
            if (!power.isInteractive) { delay(2_000); continue }
            try { accept(controller.phoneState()) }
            catch (failure: Exception) {
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                error = failure.message ?: "Your phone didn’t respond."
            }
            delay(if (snapshot?.isPlaying == true) 3_000 else 5_000)
        }
    } }

    if (busy) {
        WearList {
            item { WearScreenHeader("Moving playback", onBack = onBack) }
            item { CircularProgressIndicator(Modifier.size(28.dp)) }
            item { Text("Preparing the other player…") }
            item { TextButton(onClick = { controller.cancelTransfer() }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") } }
        }
        return
    }
    val current = snapshot
    if (current == null || current.videoId.isBlank()) {
        WearList {
            item { WearScreenHeader("Phone player", onBack = onBack) }
            item { Text(if (error.isNotBlank()) error else if (current == null) "Connecting to your phone…" else "Choose music in the companion’s phone player.") }
            item { FilledTonalButton(onClick = ::openPhone, modifier = Modifier.fillMaxWidth()) { Text("Open companion") } }
            item { FilledTonalButton(onClick = { scope.launch { controller.setPhoneView(false) } }, modifier = Modifier.fillMaxWidth()) { Text("Watch player") } }
        }
        return
    }
    val duration = current.durationMs.coerceAtLeast(0)
    val elapsed = if (current.isPlaying && !current.isBuffering) (tick - receivedAt).coerceIn(0, 15_000) else 0
    val position = (current.positionMs + elapsed).coerceIn(0, duration.coerceAtLeast(current.positionMs))
    if (page == "seek" && duration > 0) {
        SeekScreen(position, duration, { target -> send(WearCompanionBridge.REMOTE_SEEK) { put("videoId", seekId).put("positionMs", target) }; page = "player" }, { page = "player" })
        return
    }
    if (page == "devices") {
        WearList {
            item { WearScreenHeader("Play on", onBack = { page = "player" }) }
            item { Text("Currently on your phone", style = MaterialTheme.typography.bodySmall) }
            item { Button(onClick = ::bringBack, enabled = fresh, modifier = Modifier.fillMaxWidth()) { Text("Continue on watch") } }
            item { FilledTonalButton(onClick = ::openPhone, modifier = Modifier.fillMaxWidth()) { Text("Open companion") } }
            item { FilledTonalButton(onClick = { scope.launch { controller.setPhoneView(false) } }, modifier = Modifier.fillMaxWidth()) { Text("View watch player") } }
            item { Text("Viewing the watch player leaves phone playback as it is.", style = MaterialTheme.typography.bodySmall) }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
        }
        return
    }
    if (page == "volume") {
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 28.dp)
            .rotaryVolumeInput(active) { steps -> send(WearCompanionBridge.REMOTE_VOLUME_STEPS) { put("steps", steps.coerceIn(-8, 8)) } },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
            WearScreenHeader("Phone volume", onBack = { page = "player" })
            Text("${current.volume}%", style = MaterialTheme.typography.titleLarge)
            ThinProgressBar(current.volume / 100f)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton({ send(WearCompanionBridge.REMOTE_VOLUME_DOWN) }, enabled = active && current.volume > 0) { Icon(Icons.Default.Remove, "Lower phone volume") }
                IconButton({ send(WearCompanionBridge.REMOTE_VOLUME_UP) }, enabled = active && current.volume < 100) { Icon(Icons.Default.Add, "Raise phone volume") }
            }
            Text("Bezel controls phone volume", style = MaterialTheme.typography.labelSmall)
        }
        return
    }
    val styleStore: DataStoreManager = remember { org.koin.core.context.GlobalContext.get().get() }
    val style by remember { styleStore.getString("wear_player_style") }.collectAsStateWithLifecycle(initialValue = "immersive")
    Box(Modifier.fillMaxSize()) {
        if (style != "legacy" && current.artwork.isNotBlank()) AsyncImage(coil3.request.ImageRequest.Builder(context).data(current.artwork).apply {
            if (WatchOfflinePolicy.enabled) networkCachePolicy(coil3.request.CachePolicy.DISABLED)
        }.build(), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .60f)))
        PlayerDrawer(drawer, list, MaterialTheme.colorScheme.surfaceContainerHigh, player = { drag ->
            WatchPlayerFace(current.title, "Phone · ${current.artist}", current.artwork, style != "legacy", current.isPlaying,
                fresh && current.isBuffering, if (fresh) "On phone" else "Phone unavailable", if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                "${formatDurationMs(position)} / ${if (duration > 0) formatDurationMs(duration) else "—"}", active && current.canPrevious, active && current.canNext,
                active, active && duration > 0,
                onPrevious = { send(WearCompanionBridge.REMOTE_PREVIOUS) }, onToggle = { send(WearCompanionBridge.REMOTE_PLAY_PAUSE) },
                onNext = { send(WearCompanionBridge.REMOTE_NEXT) }, onSeek = { seekId = current.videoId; page = "seek" },
                onQueue = { sheet = "queue"; drawer.moveTo(scope, true) }, onMore = { sheet = "controls"; drawer.moveTo(scope, true) },
                isLiked = current.liked, onLike = { send(WearCompanionBridge.REMOTE_LIKE) }, canLike = active,
                onOutput = { page = "devices" }, onVolume = { page = "volume" }, canAdjustOutput = true, phoneOutput = true,
                failureMessage = if (!fresh) "Phone unavailable" else current.failure?.watchMessage,
                drawerModifier = drag, volumeFraction = if (tick < volumeUntil) current.volume / 100f else null,
                modifier = Modifier.rotaryVolumeInput(active && drawer.fraction == 0f && !drawer.dragging) { steps ->
                    send(WearCompanionBridge.REMOTE_VOLUME_STEPS) { put("steps", steps.coerceIn(-8, 8)) }
                })
        }) {
            item { WearScreenHeader(if (sheet == "queue") "Phone queue" else "Phone player", onBack = { drawer.moveTo(scope, false) }) }
            if (sheet == "queue") {
                items(current.queue.size) { index ->
                    val track = current.queue[index]
                    TextButton(onClick = { send(WearCompanionBridge.REMOTE_QUEUE_PLAY) { put("index", track.index).put("videoId", track.videoId).put("queueRevision", current.queueRevision) } },
                        enabled = active, modifier = Modifier.fillMaxWidth()) { Text(track.title, maxLines = 2) }
                }
                if (current.queue.size < current.queueSize) item { Text("${current.queueSize} tracks · showing nearby tracks", style = MaterialTheme.typography.bodySmall) }
            } else {
                item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton({ send(WearCompanionBridge.REMOTE_SHUFFLE) }, enabled = active) { Icon(Icons.Default.Shuffle, if (current.shuffle) "Shuffle on" else "Shuffle off") }
                    IconButton({ send(WearCompanionBridge.REMOTE_REPEAT) }, enabled = active) { Icon(if (current.repeatMode == 1) Icons.Default.RepeatOne else Icons.Default.Repeat, "Repeat mode ${current.repeatMode}") }
                    IconButton({ sheet = "queue" }, enabled = fresh) { Icon(Icons.Default.QueueMusic, "Phone queue") }
                } }
                item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton(::bringBack, enabled = fresh) { Icon(Icons.Default.Watch, "Continue on watch") }
                    IconButton({ page = "volume" }, enabled = active) { Icon(Icons.Default.VolumeUp, "Phone volume") }
                    IconButton({ seekId = current.videoId; page = "seek" }, enabled = active && duration > 0) { Icon(Icons.Default.Timelapse, "Seek on phone") }
                } }
            }
            if (error.isNotBlank()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
