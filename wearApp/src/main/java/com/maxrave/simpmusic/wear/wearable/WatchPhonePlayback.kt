package com.maxrave.simpmusic.wear.wearable

import android.os.SystemClock
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.CapabilityClient
import com.maxrave.common.*
import com.maxrave.data.playback.DeviceHandoffEngine
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.media3.service.PlaybackServiceConnection
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import kotlin.coroutines.resume

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WatchPhonePlayback(private val app: WearSimpMusicApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine by lazy { DeviceHandoffEngine({ GlobalContext.get().get<MediaPlayerHandler>() }, {
        app.preparePlaybackCaches(); PlaybackServiceConnection.get(app).ensureConnected()
    }, { PlaybackServiceConnection.get(app).confirmPlaybackStarted() }) }
    private val endpoint by lazy { HandoffEndpoint(engine, SystemClock::elapsedRealtime) }
    private var expiry: Job? = null
    private var transferJob: Deferred<HandoffResult>? = null
    private var previousView = false
    private var incomingKey = ""
    val busy = MutableStateFlow(false)
    val incoming = MutableStateFlow("")
    val notice = MutableStateFlow("")
    private val settings: DataStoreManager get() = GlobalContext.get().get()

    internal fun enqueue(block: suspend CoroutineScope.() -> Unit) { scope.launch(block = block) }

    suspend fun setPhoneView(enabled: Boolean) {
        settings.putString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS, if (enabled) DataStoreManager.TRUE else DataStoreManager.FALSE)
        app.playbackSurfaces.selectPhone(enabled)
    }

    suspend fun transport(action: String) {
        WatchTransportControls(
            phoneSelected = { settings.getString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).first() == DataStoreManager.TRUE },
            phone = { command(JSONObject().put("command", it)); Unit },
            watch = { GlobalContext.get().get<MediaPlayerHandler>().onPlayerEvent(it) },
        ).dispatch(action)
    }

    fun localPlaybackStarted() {
        if (busy.value || incoming.value.isNotEmpty()) return
        scope.launch {
            if (settings.getString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).first() == DataStoreManager.TRUE) {
                setPhoneView(false)
                runCatching { command(JSONObject().put("command", WearCompanionBridge.REMOTE_PAUSE)) }
                    .onFailure { notice.value = "Watch playback started. Check that your phone has stopped." }
            }
        }
    }

    suspend fun handle(owner: String, payload: JSONObject): JSONObject = withPlaybackTransferWakeLock(app) {
        endpoint.cancelPreparation(owner, payload)
        if (payload.optString("operation") == "capabilities") return@withPlaybackTransferWakeLock JSONObject().put("handoffVersion", PlaybackHandoff.VERSION)
        app.preparePlaybackCaches()
        if (payload.optString("operation") == "prepare" && WatchOfflinePolicy.enabled) {
            com.maxrave.simpmusic.wear.offline.OfflineMode(app).refreshReady()
        }
        val result = endpoint.execute(owner, payload)
        com.maxrave.media3.history.ListeningHistory.get(app).handoff(payload, result)
        val incomingTicket = owner + ":" + payload.getString("transfer")
        when (payload.optString("operation")) {
            "begin" -> {
                if (!PlaybackHandoff.isPendingStep("begin", result.optString("state"))) {
                    if (incomingKey == incomingTicket) { incoming.value = ""; expiry?.cancel() }
                    return@withPlaybackTransferWakeLock result
                }
                if (incomingKey != incomingTicket) {
                    incomingKey = incomingTicket
                    previousView = settings.getString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).first() == DataStoreManager.TRUE
                }
                incoming.value = if (result.optString("state") == "prepared") "Ready to continue here" else "Receiving playback…"
                expiry?.cancel()
                expiry = scope.launch {
                    delay(180_000)
                    runCatching { endpoint.execute(owner, PlaybackHandoff.request("expire", payload.getString("transfer"))) }
                    if (incomingKey == incomingTicket) incoming.value = ""
                }
            }
            "prepare" -> incoming.value = "Ready to continue here"
            "commit" -> {
                if (result.optBoolean("newlyCommitted")) setPhoneView(false)
                if (incomingKey == incomingTicket) { incoming.value = ""; expiry?.cancel() }
            }
            "finish" -> if (result.optBoolean("finished")) setPhoneView(true)
            "cancel" -> {
                if (incomingKey == incomingTicket) {
                    if (result.optString("state") == "cancelled" && settings.getString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).first() != DataStoreManager.TRUE) setPhoneView(previousView)
                    incoming.value = ""; expiry?.cancel()
                }
            }
        }
        result
    }

    fun localPeer() = HandoffPeer { handle("local", it) }

    suspend fun phoneNode(): String = withTimeout(6_000) {
        suspendCancellableCoroutine { continuation ->
            Wearable.getCapabilityClient(app).getCapability("simpmusic_phone_player_v1", CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener { if (continuation.isActive) continuation.resume(it.nodes.sortedByDescending { node -> node.isNearby }.firstOrNull()?.id.orEmpty()) }
                .addOnFailureListener { if (continuation.isActive) continuation.resume("") }
        }
    }.also { require(it.isNotBlank()) { "Connect your phone and update the companion to 0.4.0 for phone playback." } }

    suspend fun continueOnPhone(): HandoffResult = transfer(true)
    suspend fun continueOnWatch(): HandoffResult = transfer(false)

    private suspend fun transfer(toPhone: Boolean): HandoffResult {
        check(!busy.value) { "A playback transfer is already in progress." }
        busy.value = true
        val job = scope.async { try { withPlaybackTransferWakeLock(app) { withTimeout(180_000) {
            val remote = remoteHandoffPeer(app, phoneNode())
            val result = if (toPhone) movePlayback(localPeer(), remote) else movePlayback(remote, localPeer())
            setPhoneView(toPhone)
            result
        } } } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { notice.value = error.message ?: "Couldn’t transfer playback."; throw error }
        finally {
            busy.value = false
            withContext(NonCancellable) { if (app.playbackHandler?.player?.isPlaying == true) setPhoneView(false) }
        } }
        transferJob = job
        return job.await()
    }

    fun cancelTransfer() { transferJob?.cancel() }

    suspend fun openPhonePlayer() {
        val node = phoneNode()
        val executor = androidx.core.content.ContextCompat.getMainExecutor(app)
        withTimeout(10_000) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("simpmusicwear://player/phone")).addCategory(android.content.Intent.CATEGORY_BROWSABLE).setPackage(app.packageName)
                val future = androidx.wear.remote.interactions.RemoteActivityHelper(app, executor).startRemoteActivity(intent, node)
                future.addListener({
                    if (continuation.isActive) {
                        runCatching { future.get() }.fold(onSuccess = { continuation.resume(Unit) },
                            onFailure = { continuation.resumeWith(Result.failure(IllegalStateException("Open the companion on your phone, then try again."))) })
                    }
                }, executor)
            }
        }
    }

    suspend fun phoneState(): WatchPlaybackSnapshot {
        val reply = requestPlaybackDevice(app, phoneNode(), WearCompanionBridge.ACTION_PLAYBACK_STATE, timeoutMs = 7_000)
            ?: error("Your phone didn’t respond. Check its connection.")
        check(reply.ok) { "Update the companion to 0.4.0 to control phone playback." }
        return (decodeWatchPlayback(JSONObject(reply.data.orEmpty())) ?: error("Open the companion’s phone player, or update both apps."))
            .also { app.playbackSurfaces.onPhonePlayback(it.title, it.isPlaying) }
    }

    suspend fun command(payload: JSONObject): WatchPlaybackSnapshot? {
        val reply = requestPlaybackDevice(app, phoneNode(), WearCompanionBridge.ACTION_REMOTE, payload.put("phonePlayer", true))
            ?: error("Your phone didn’t confirm this control. Refresh and try again.")
        check(reply.ok) { reply.message.ifBlank { "Couldn’t control the phone player." } }
        return reply.data?.let { decodeWatchPlayback(JSONObject(it)) }?.also { app.playbackSurfaces.onPhonePlayback(it.title, it.isPlaying) }
    }
}
