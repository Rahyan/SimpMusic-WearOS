package com.maxrave.simpmusic.companion.playback

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import com.maxrave.common.*
import com.maxrave.data.di.loader.loadAllModules
import com.maxrave.data.playback.DeviceHandoffEngine
import com.maxrave.data.playback.devicePlaybackSnapshot
import com.maxrave.data.playback.toTrack
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.media3.service.PlaybackServiceConnection
import com.maxrave.simpmusic.companion.CompanionApplication
import com.maxrave.simpmusic.companion.PlaybackReceipt
import com.maxrave.simpmusic.companion.bridge.ReceivedWatchPlayback
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import java.io.File

/** Optional phone player. Viewing/controlling the watch does not initialise this engine. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PhonePlaybackRuntime(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val restoring = Mutex()
    private val persisting = Mutex()
    private val bridgeMutex = Mutex()
    private val replies = BridgeReplyCache()
    private var initialized = false
    private var queueRestored = false
    private var handler: MediaPlayerHandler? = null
    private var persistJob: Job? = null
    private var incomingExpiry: Job? = null
    private var transferJob: Deferred<HandoffResult>? = null
    private var persistedRevision = ""
    private var suppressPersistence = false
    private var previousOutput = "watch"
    private var incomingKey = ""
    private val session = PhoneSession(context)
    val transferBusy = MutableStateFlow(false)
    val transferError = MutableStateFlow("")
    fun clearTransferError() { transferError.value = "" }
    val incomingTransfer = MutableStateFlow("")
    private val uiPreferences = context.getSharedPreferences("phone_player_ui", Context.MODE_PRIVATE)
    val output = MutableStateFlow(uiPreferences.getString("output", "watch").takeIf { it == "phone" } ?: "watch")
    internal val catalog by lazy { PhoneCatalog(context, this) }
    private val engine by lazy { DeviceHandoffEngine({ checkNotNull(handler) }, ::connect) { PlaybackServiceConnection.get(context).confirmPlaybackStarted() } }
    private val endpoint by lazy { HandoffEndpoint(engine, SystemClock::elapsedRealtime) }
    private val queueFile get() = File(context.filesDir, "phone-player-queue.json")
    private val position get() = context.getSharedPreferences("phone_player_position", Context.MODE_PRIVATE)

    fun selectOutput(value: String) {
        require(value in setOf("watch", "phone"))
        output.value = value
        uiPreferences.edit().putString("output", value).apply()
    }

    suspend fun audioSessionId(): Int = withContext(Dispatchers.Main.immediate) {
        initializePlayback()
        handler?.player?.audioSessionId ?: 0
    }

    internal fun enqueue(block: suspend CoroutineScope.() -> Unit) { scope.launch(block = block) }

    internal suspend fun bridgeRequest(node: String, request: String, action: String, payload: JSONObject): String {
        if (action == PlaybackHandoff.ACTION) endpoint.cancelPreparation(node, payload)
        return bridgeMutex.withLock {
            val key = "$node:$request:$action"
            replies.get(key, SystemClock.elapsedRealtime())?.let { return@withLock it }
            val response = JSONObject().put("requestId", request).put("action", action)
            try {
                val data = when (action) {
                    PlaybackHandoff.ACTION -> withTimeout(PlaybackHandoff.stepTimeoutMs(payload.optString("operation"))) { handoff(node, payload) }
                    WearCompanionBridge.ACTION_PLAYBACK_STATE -> playbackData()
                    else -> this@PhonePlaybackRuntime.action(payload)
                }
                response.put("ok", true).put("message", "").put("data", data)
            } catch (_: TimeoutCancellationException) {
                response.put("ok", false).put("message", "The phone took too long to prepare playback. Open the companion and try again.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                response.put("ok", false).put("message", error.message?.take(256) ?: "Couldn’t open the phone player. Open the companion and try again.")
            }
            val body = response.toString()
            replies.put(key, body, SystemClock.elapsedRealtime())
            body
        }
    }

    @Synchronized fun initializePlayback() {
        if (initialized) return
        check(Looper.myLooper() == Looper.getMainLooper()) { "Initialise the player on its application thread." }
        if (GlobalContext.getOrNull() == null) startKoin {
            androidContext(context.applicationContext)
            loadAllModules(onMediaItemChanged = { schedulePersist() }, onPlayingChanged = { _, playing ->
                schedulePersist()
                persistJob?.cancel()
                if (playing) persistJob = scope.launch { while (isActive) { delay(10_000); persist() } }
            }, allowStartupRestore = false)
        }
        handler = GlobalContext.get().get()
        // Local I/O only: a stale full-phone fallback session must not resurrect after companion sign-out.
        runBlocking(Dispatchers.IO) { session.sanitizeLocalSession() }
        initialized = true
    }

    private suspend fun ensureInitialized() = withContext(Dispatchers.Main.immediate) { initializePlayback() }

    suspend fun connect() {
        ensureInitialized()
        restorePausedQueue()
        PlaybackServiceConnection.get(context).ensureConnected()
    }

    suspend fun open() {
        ensureInitialized()
        restorePausedQueue()
        session.synchronize()
    }

    internal suspend fun playbackPreferences(): com.maxrave.domain.manager.DataStoreManager {
        ensureInitialized()
        // Restore local metadata before listeners can save an empty queue. No stream or session request.
        restorePausedQueue()
        return GlobalContext.get().get()
    }

    private suspend fun restorePausedQueue() {
        restoring.withLock {
            if (queueRestored) return@withLock
            withContext(Dispatchers.Main.immediate) {
                currentCoroutineContext().ensureActive()
                if (checkNotNull(handler).player.mediaItemCount != 0 || !queueFile.exists()) {
                    queueRestored = true
                    return@withContext
                }
                val saved = withContext(Dispatchers.IO) { readSavedQueue() }
                currentCoroutineContext().ensureActive()
                if (saved == null) {
                    // A corrupt saved queue is not a reason to retry restoration on every status poll.
                    queueRestored = true
                    return@withContext
                }
                suppressPersistence = true
                try {
                    val tracks = saved.tracks.map(HandoffTrack::toTrack)
                    checkNotNull(handler).prepareTransferredQueue(QueueData.Data(tracks, tracks[saved.frame.index],
                        saved.playlistId.ifBlank { null }, saved.playlistName.ifBlank { null }, PlaylistType.PLAYLIST),
                        saved.frame.index, saved.frame.positionMs, saved.shuffle, saved.repeat, saved.shuffleOrder, preparePlayer = false)
                    currentCoroutineContext().ensureActive()
                    queueRestored = true
                } finally { suppressPersistence = false }
            }
        }
    }

    suspend fun browse(request: CatalogRequest): CatalogPage {
        open()
        return withContext(Dispatchers.IO) { catalog.browse(request) }
    }

    suspend fun catalogCommand(item: CatalogItem, command: CatalogCommand): String {
        open()
        check(!transferBusy.value && incomingTransfer.value.isEmpty()) { "Wait for the playback transfer to finish." }
        val result = catalog.command(item, command)
        persist()
        return result
    }

    suspend fun handoff(owner: String, payload: JSONObject): JSONObject = withPlaybackTransferWakeLock(context) {
        if (payload.optString("operation") == "capabilities") return@withPlaybackTransferWakeLock JSONObject().put("handoffVersion", PlaybackHandoff.VERSION)
        ensureInitialized()
        restorePausedQueue()
        if (payload.optString("operation") in setOf("begin", "capture")) open()
        if (payload.optString("operation") == "prepare") session.synchronize()
        val reply = endpoint.execute(owner, payload)
        com.maxrave.media3.history.ListeningHistory.get(context).handoff(payload, reply)
        val state = reply.optString("state")
        val incomingTicket = owner + ":" + payload.getString("transfer")
        if (PlaybackHandoff.isPendingStep(payload.optString("operation"), state)) {
            if (payload.optString("operation") == "begin" && incomingKey != incomingTicket) {
                incomingKey = incomingTicket; previousOutput = output.value
            }
            incomingTransfer.value = if (state == "prepared") "Ready to continue here" else "Receiving your queue…"
            incomingExpiry?.cancel()
            incomingExpiry = scope.launch {
                delay(180_000)
                runCatching { endpoint.execute(owner, PlaybackHandoff.request("expire", payload.getString("transfer"))) }
                if (incomingKey == incomingTicket) incomingTransfer.value = ""
            }
        }
        if (payload.optString("operation") == "begin" && state == "committed" && incomingKey == incomingTicket) {
            incomingExpiry?.cancel(); incomingTransfer.value = ""
        }
        if (payload.optString("operation") in setOf("commit", "cancel")) {
            if (incomingKey == incomingTicket) { incomingExpiry?.cancel(); incomingTransfer.value = "" }
            if (reply.optBoolean("newlyCommitted")) selectOutput("phone")
            if (payload.optString("operation") == "cancel" && state == "cancelled" &&
                incomingKey == incomingTicket && output.value == "phone") selectOutput(previousOutput)
            persist()
        }
        if (payload.optString("operation") == "finish" && reply.optBoolean("finished")) selectOutput("watch")
        reply
    }

    fun localPeer() = HandoffPeer { handoff("local", it) }

    suspend fun transfer(source: HandoffPeer, destination: HandoffPeer): HandoffResult {
        check(!transferBusy.value) { "A playback transfer is already in progress." }
        transferBusy.value = true
        transferError.value = ""
        val job = scope.async {
            try { withPlaybackTransferWakeLock(context) { withTimeout(180_000) { movePlayback(source, destination) } } }
            catch (timeout: TimeoutCancellationException) {
                transferError.value = "The transfer took too long. Check the other player before trying again."
                throw timeout
            } catch (cancelled: CancellationException) {
                transferError.value = "Transfer cancelled."
                throw cancelled
            } catch (error: Exception) {
                transferError.value = error.message ?: "Couldn’t transfer playback. Try again."
                throw error
            } finally { transferBusy.value = false; withContext(NonCancellable) { persist() } }
        }
        transferJob = job
        return job.await()
    }

    fun cancelTransfer() { transferJob?.cancel() }

    suspend fun playbackData(): JSONObject = withContext(Dispatchers.Main.immediate) {
        ensureInitialized()
        restorePausedQueue()
        val audio = context.getSystemService(AudioManager::class.java)
        val max = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
        val volume = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        checkNotNull(handler).devicePlaybackSnapshot(volume * 100 / max)
    }

    internal suspend fun playback(): ReceivedWatchPlayback? {
        if (!initialized) return null
        val state = decodeWatchPlayback(playbackData()) ?: return null
        return ReceivedWatchPlayback(state, PlaybackReceipt(SystemClock.elapsedRealtime()))
    }

    suspend fun action(payload: JSONObject): JSONObject = withContext(Dispatchers.Main.immediate) {
        ensureInitialized(); restorePausedQueue()
        check(!transferBusy.value && incomingTransfer.value.isEmpty()) { "Wait for the playback transfer to finish." }
        val handler = checkNotNull(handler)
        val command = payload.getString("command")
        if (command in setOf(WearCompanionBridge.REMOTE_PLAY_PAUSE, WearCompanionBridge.REMOTE_QUEUE_PLAY,
                WearCompanionBridge.REMOTE_NEXT, WearCompanionBridge.REMOTE_PREVIOUS)) session.synchronize()
        val queue = handler.queueData.value?.data?.listTracks.orEmpty()
        if (command in setOf(WearCompanionBridge.REMOTE_QUEUE_PLAY, WearCompanionBridge.REMOTE_QUEUE_REMOVE, WearCompanionBridge.REMOTE_QUEUE_MOVE)) {
            val index = payload.getInt("index")
            require(index in queue.indices && queue[index].videoId == payload.optString("videoId") &&
                payload.optString("queueRevision") == bridgeDigest(queue.joinToString("\n") { it.videoId })) { "The phone queue changed. Refresh and try again." }
        }
        when (command) {
            WearCompanionBridge.REMOTE_PLAY_PAUSE -> {
                require(handler.player.mediaItemCount > 0) { "Choose a song on your phone first." }
                connect()
                if (handler.playbackFailure.value != null) handler.retryCurrentStream() else handler.onPlayerEvent(PlayerEvent.PlayPause)
            }
            WearCompanionBridge.REMOTE_NEXT -> { connect(); handler.onPlayerEvent(PlayerEvent.Next) }
            WearCompanionBridge.REMOTE_PREVIOUS -> { connect(); handler.onPlayerEvent(PlayerEvent.Previous) }
            WearCompanionBridge.REMOTE_SHUFFLE -> handler.onPlayerEvent(PlayerEvent.Shuffle)
            WearCompanionBridge.REMOTE_REPEAT -> handler.onPlayerEvent(PlayerEvent.Repeat)
            WearCompanionBridge.REMOTE_LIKE -> handler.toggleLike()
            WearCompanionBridge.REMOTE_PAUSE -> handler.player.pause()
            WearCompanionBridge.REMOTE_VOLUME_STEPS -> {
                val steps = payload.getInt("steps")
                require(steps in -8..8) { "Invalid volume adjustment." }
                val audio = context.getSystemService(AudioManager::class.java)
                repeat(kotlin.math.abs(steps)) { audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    if (steps > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) }
            }
            WearCompanionBridge.REMOTE_SEEK -> {
                require(payload.optString("videoId") == handler.player.currentMediaItem?.mediaId && handler.getPlayerDuration() > 0) { "The phone track changed. Refresh and try again." }
                handler.player.seekTo(payload.getLong("positionMs").coerceIn(0, handler.getPlayerDuration()))
            }
            WearCompanionBridge.REMOTE_QUEUE_PLAY -> { connect(); handler.playMediaItemInMediaSource(payload.getInt("index")) }
            WearCompanionBridge.REMOTE_QUEUE_REMOVE -> handler.removeMediaItem(payload.getInt("index"))
            WearCompanionBridge.REMOTE_QUEUE_MOVE -> {
                require(payload.getInt("to") in queue.indices) { "Invalid queue destination." }
                handler.swap(payload.getInt("index"), payload.getInt("to"))
            }
            WearCompanionBridge.REMOTE_VOLUME_UP, WearCompanionBridge.REMOTE_VOLUME_DOWN -> context.getSystemService(AudioManager::class.java)
                ?.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (command == WearCompanionBridge.REMOTE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
            else -> error("This phone player control is unavailable. Update both apps.")
        }
        persist()
        playbackData()
    }

    suspend fun profiles(payload: JSONObject): JSONObject {
        ensureInitialized()
        val result = if (payload.optString("operation") == "SELECT_ACCOUNT") session.select(payload)
            else session.profiles(payload.optBoolean("refresh"))
        if (payload.optString("operation") == "SELECT_ACCOUNT") catalog.clear()
        return result
    }

    suspend fun clearSession() {
        ensureInitialized(); session.clear(); catalog.clear()
    }

    private fun schedulePersist() {
        if (!initialized || !queueRestored || suppressPersistence) return
        scope.launch { runCatching { persist() } }
    }

    // Callbacks and the position timer can overlap while file I/O suspends the player thread.
    private suspend fun persist() = persisting.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (!initialized || !queueRestored || suppressPersistence || incomingTransfer.value.isNotEmpty()) return@withContext
            val queue = runCatching { engine.capture() }.getOrNull() ?: return@withContext
            if (queue.tracks.isEmpty()) {
                withContext(Dispatchers.IO) { AtomicFile(queueFile).delete() }
                position.edit().clear().apply(); persistedRevision = ""
                return@withContext
            }
            if (queue.frame.index !in queue.tracks.indices) return@withContext
            position.edit().putInt("index", queue.frame.index).putLong("position", queue.frame.positionMs).apply()
            val persistKey = bridgeDigest(queue.revision + ":${queue.shuffle}:${queue.repeat}:${queue.shuffleOrder}:${queue.playlistId}:${queue.playlistName}")
            if (persistedRevision == persistKey) return@withContext
            val data = queue.header().put("tracks", JSONArray().also { rows -> queue.tracks.forEach { rows.put(it.toJson()) } }).toString()
            if (data.toByteArray(Charsets.UTF_8).size > PlaybackHandoff.MAX_BYTES) return@withContext
            withContext(Dispatchers.IO) {
                val file = AtomicFile(queueFile)
                val output = file.startWrite()
                try { output.write(data.toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
                catch (error: Exception) { file.failWrite(output); throw error }
            }
            persistedRevision = persistKey
        }
    }

    private fun readSavedQueue(): HandoffQueue? = runCatching {
        if (queueFile.length() > PlaybackHandoff.MAX_BYTES) return@runCatching null
        val json = JSONObject(AtomicFile(queueFile).readFully().toString(Charsets.UTF_8))
        val rows = json.getJSONArray("tracks")
        require(rows.length() in 1..PlaybackHandoff.MAX_TRACKS)
        val tracks = (0 until rows.length()).map { HandoffTrack.fromJson(rows.getJSONObject(it)) }
        val frame = HandoffFrame(position.getInt("index", json.getInt("index")).coerceIn(tracks.indices),
            position.getLong("position", json.getLong("positionMs")).coerceAtLeast(0), false)
        val order = json.optJSONArray("shuffleOrder") ?: JSONArray()
        val indices = (0 until order.length()).map(order::getInt)
        val shuffle = json.optBoolean("shuffle")
        val repeat = json.optInt("repeat")
        require(repeat in 0..2 && (!shuffle || indices.size == tracks.size && indices.toSet() == tracks.indices.toSet()))
        HandoffQueue(tracks, frame, shuffle, repeat, json.optString("playlistId"), json.optString("playlistName"), indices)
    }.getOrNull()

    companion object {
        fun get(context: Context): PhonePlaybackRuntime = (context.applicationContext as CompanionApplication).phonePlayback
    }
}
