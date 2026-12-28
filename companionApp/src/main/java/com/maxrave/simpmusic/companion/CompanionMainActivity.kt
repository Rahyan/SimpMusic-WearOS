package com.maxrave.simpmusic.companion

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogPage
import com.maxrave.common.CatalogRequest
import com.maxrave.common.MusicToolOperation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.common.WearCompanionBridge
import com.maxrave.simpmusic.companion.bridge.ReceivedWatchPlayback
import com.maxrave.simpmusic.companion.bridge.ConnectedNode
import com.maxrave.simpmusic.companion.bridge.requestWatch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.maxrave.simpmusic.companion.bridge.CompanionStore
import com.maxrave.simpmusic.companion.bridge.getConnectedNodes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

class CompanionMainActivity : ComponentActivity() {
    private var incomingShare by mutableStateOf<CatalogItem?>(null)
    private var shareError by mutableStateOf("")
    private var phonePlayerRequests by mutableStateOf(0)
    private var normalLaunch by mutableStateOf(false)
    override fun onStart() { super.onStart(); com.maxrave.common.WatchPlaybackWork.activityVisible = true }
    override fun onStop() { com.maxrave.common.WatchPlaybackWork.activityVisible = false; super.onStop() }

    private fun receiveShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW && intent.data?.scheme == "simpmusicwear" && intent.data?.host == "player" && intent.data?.path == "/phone") {
            incomingShare = null; shareError = ""
            com.maxrave.simpmusic.companion.playback.PhonePlaybackRuntime.get(this).selectOutput("phone")
            phonePlayerRequests++
            return
        }
        if (intent?.action != Intent.ACTION_SEND) return
        incomingShare = parseMusicShareLink(runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull().orEmpty())
        shareError = if (incomingShare == null) "Share a YouTube or YouTube Music song or playlist link." else ""
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        normalLaunch = intent.action == Intent.ACTION_MAIN
        receiveShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        normalLaunch = intent.action == null || intent.action == Intent.ACTION_MAIN
        phonePlayerRequests = savedInstanceState?.getInt(STATE_PHONE_PLAYER_REQUESTS) ?: 0
        incomingShare = savedInstanceState?.getString(STATE_PENDING_SHARE)?.let { value ->
            runCatching { CatalogItem.fromJson(JSONObject(value)) }.getOrNull()
        }
        shareError = savedInstanceState?.getString(STATE_SHARE_ERROR).orEmpty()
        if (savedInstanceState == null) receiveShare(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            CompanionTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
                    CompanionHomeScreen(incomingShare, shareError, phonePlayerRequests, normalLaunch) { incomingShare = null; shareError = "" }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_PHONE_PLAYER_REQUESTS, phonePlayerRequests)
        outState.putString(STATE_PENDING_SHARE, incomingShare?.toJson()?.toString())
        outState.putString(STATE_SHARE_ERROR, shareError)
        super.onSaveInstanceState(outState)
    }

    private companion object {
        const val STATE_PHONE_PLAYER_REQUESTS = "simpmusic_phone_player_requests"
        const val STATE_PENDING_SHARE = "simpmusic_pending_share"
        const val STATE_SHARE_ERROR = "simpmusic_share_error"
    }
}

private data class CompanionUiState(
    val connectedNodes: List<ConnectedNode> = emptyList(),
    val playback: ReceivedWatchPlayback? = null,
    val hasCookie: Boolean = false,
    val isSessionExpired: Boolean = false,
    val requiresRelogin: Boolean = false,
    val reloginReason: String = "",
    val diagnostics: String = "",
    val lastResponse: String = "",
    val logs: String = "",
    val sessionSavedAt: Long = 0L,
)

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun CompanionHomeScreen(incomingShare: CatalogItem?, shareError: String, phonePlayerRequests: Int, normalLaunch: Boolean, onShareHandled: () -> Unit) {
    SyncCompanionPalette()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var uiState by remember { mutableStateOf(CompanionUiState(
        sessionSavedAt = CompanionStore.getSessionState(context).savedAtMillis,
    )) }
    var selectedNodeId by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val phoneRuntime = remember { com.maxrave.simpmusic.companion.playback.PhonePlaybackRuntime.get(context) }
    val output by phoneRuntime.output.collectAsStateWithLifecycle()
    val transferring by phoneRuntime.transferBusy.collectAsStateWithLifecycle()
    val receiving by phoneRuntime.incomingTransfer.collectAsStateWithLifecycle()
    val transferError by phoneRuntime.transferError.collectAsStateWithLifecycle()
    val phoneMode = output == "phone"
    var phonePlayback by remember { mutableStateOf<ReceivedWatchPlayback?>(null) }
    var phoneError by remember { mutableStateOf("") }
    var phoneReload by remember { mutableStateOf(0) }
    var phoneProfileRequired by remember { mutableStateOf(false) }
    var pendingOutput by rememberSaveable { mutableStateOf<String?>(null) }
    var viewedFrom by rememberSaveable { mutableStateOf<String?>(null) }
    var playbackSelectionNodeId by rememberSaveable { mutableStateOf(selectedNodeId) }
    var checkingOutput by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var catalogBusy by remember { mutableStateOf(false) }
    var discover by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var settingsPage by rememberSaveable { mutableStateOf("root") }
    var watchSettingChoice by remember { mutableStateOf<com.maxrave.common.WatchSetting?>(null) }
    var library by rememberSaveable { mutableStateOf(false) }
    var downloads by rememberSaveable { mutableStateOf(false) }
    var alternatives by remember { mutableStateOf<CatalogItem?>(null) }
    var playlistTarget by remember { mutableStateOf<CatalogItem?>(null) }
    var shortcutTarget by remember { mutableStateOf<CatalogItem?>(null) }
    var libraryRevision by remember { mutableStateOf(0L) }
    var catalogRevision by rememberSaveable { mutableStateOf(0L) }
    val tabState = rememberSaveableStateHolder()
    val discoveryStateKey = "discovery:$output:${uiState.sessionSavedAt}:$catalogRevision"
    var previousDiscoveryKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(discoveryStateKey) {
        previousDiscoveryKey?.takeIf { it != discoveryStateKey }?.let(tabState::removeState)
        previousDiscoveryKey = discoveryStateKey
    }
    LaunchedEffect(selectedNodeId) {
        playlistTarget = null; shortcutTarget = null; alternatives = null; watchSettingChoice = null
        // A recreated composition is not a watch change. Keep its restored dialog and view-only return.
        if (playbackSelectionNodeId != selectedNodeId) {
            pendingOutput = null; viewedFrom = null
            playbackSelectionNodeId = selectedNodeId
        }
    }
    LaunchedEffect(output, transferring) {
        if (phoneMode) { discover = false; library = false; downloads = false }
        if (!transferring && pendingOutput == output) pendingOutput = null
    }

    suspend fun refreshUiState() {
        val nodes = getConnectedNodes(context)
        if (nodes.none { it.id == selectedNodeId }) selectedNodeId = nodes.firstOrNull()?.id.orEmpty()
        val sessionState = CompanionStore.getSessionState(context)
        uiState =
            uiState.copy(
                connectedNodes = nodes,
                playback = if (selectedNodeId.isBlank()) null else CompanionStore.getPlayback(context, selectedNodeId),
                hasCookie = sessionState.hasCookie,
                isSessionExpired = sessionState.isExpired,
                requiresRelogin = sessionState.requiresRelogin,
                reloginReason = sessionState.reloginReason,
                diagnostics = CompanionStore.getLastDiagnostics(context),
                lastResponse = CompanionStore.getLastResponse(context),
                logs = CompanionStore.getLog(context),
                sessionSavedAt = sessionState.savedAtMillis,
            )
    }

    suspend fun sendWatchAction(action: String, payload: JSONObject): Boolean {
        if (busy || selectedNodeId.isBlank()) return false
        val target = selectedNodeId
        if (action == WearCompanionBridge.ACTION_SYNC_SESSION || action == WearCompanionBridge.ACTION_LOGOUT) catalogRevision++
        busy = true
        feedback = "Waiting for watch…"
        return try {
            val reply = requestWatch(context, target, action, payload,
                when (action) {
                    WearCompanionBridge.ACTION_SYNC_SESSION -> 45_000
                    WearCompanionBridge.ACTION_CATALOG_COMMAND -> 35_000
                    else -> 15_000
                })
            feedback = watchActionFeedback(action, reply)
            reply?.data?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.let { CompanionStore.savePlayback(context, target, it) }
            refreshUiState()
            reply?.ok == true
        } finally { busy = false }
    }

    suspend fun loadCatalog(request: CatalogRequest): CatalogPage {
        if (phoneMode) {
            catalogBusy = true
            return try { phoneRuntime.browse(request) } finally { catalogBusy = false }
        }
        val target = selectedNodeId
        check(target.isNotBlank()) { "Connect your watch to browse music." }
        catalogBusy = true
        try {
            val reply = requestWatch(context, target, WearCompanionBridge.ACTION_CATALOG, request.toJson(), 30_000)
                ?: error("No response from your watch. Check the connection and try again.")
            check(reply.ok) {
                if (reply.message.startsWith("Unsupported action")) "Update the watch app to use companion music browsing."
                else reply.message.ifBlank { "Your watch couldn’t load this music." }
            }
            return try { CatalogPage.fromJson(JSONObject(checkNotNull(reply.data))) }
            catch (_: Exception) { error("The watch sent an invalid music response. Update both apps and try again.") }
        } finally { catalogBusy = false }
    }

    suspend fun requestMusicTools(payload: JSONObject, target: String, timeoutMs: Long): JSONObject {
        val reply = requestWatch(context, target, WearCompanionBridge.ACTION_MUSIC_TOOLS, payload, timeoutMs)
            ?: error("The watch did not confirm this action. Refresh its library before trying again.")
        check(target == selectedNodeId) { "The selected watch changed. Refresh its library." }
        check(reply.ok) { if (reply.message.startsWith("Unsupported action")) "Update the watch app to manage playlists, tiles and mixes."
            else reply.message.ifBlank { "Couldn’t update your watch." } }
        return JSONObject(checkNotNull(reply.data))
    }

    suspend fun musicTools(payload: JSONObject): JSONObject {
        check(!busy && selectedNodeId.isNotBlank()) { "Connect your watch before managing its music." }
        val target = selectedNodeId
        busy = true
        try {
            val op = payload.optString("operation")
            if (op in listOf("PLAYLISTS", "PLAYLIST", "CREATE_PLAYLIST", "SAVE_PLAYLIST")) payload.put("paged", true)
            val response = requestMusicTools(payload, target, 35_000)
            val result = if (op in listOf("PLAYLIST", "CREATE_PLAYLIST", "SAVE_PLAYLIST")) {
                readPlaylistPages(response) { next -> requestMusicTools(next, target, 35_000) }
            } else response
            if (op !in listOf("PREVIEW_PLAYLIST_ADD", "PLAYLISTS", "PLAYLIST", "SHORTCUTS", "MIXES", "DOWNLOADS", "DOWNLOAD_VERSIONS")) libraryRevision++
            return result
        } finally { busy = false }
    }

    suspend fun loadDownloads(payload: JSONObject): JSONObject {
        check(!busy && selectedNodeId.isNotBlank()) { "Connect your watch to manage downloads." }
        return requestMusicTools(JSONObject(payload.toString()).put("operation", MusicToolOperation.DOWNLOADS.name), selectedNodeId, 10_000)
    }

    suspend fun mixStatus(): JSONObject {
        check(!busy && selectedNodeId.isNotBlank())
        return requestMusicTools(JSONObject().put("operation", "MIXES"), selectedNodeId, 8_000)
    }

    suspend fun sendSessionToWatch() {
        val session = CompanionStore.getSessionState(context)
        if (!session.hasCookie || session.isExpired || session.requiresRelogin) {
            feedback = "Sign in on your phone before syncing."; return
        }
        sendWatchAction(WearCompanionBridge.ACTION_SYNC_SESSION, JSONObject().put("cookie", CompanionStore.getCookie(context)))
    }

    suspend fun revokeSession() {
        if (selectedNodeId.isNotBlank() && !sendWatchAction(WearCompanionBridge.ACTION_LOGOUT, JSONObject())) return
        CompanionStore.clearCookie(context)
        phoneRuntime.clearSession()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        catalogRevision++
        feedback = if (selectedNodeId.isBlank()) "Phone session cleared. Connect your watch to sign out there." else "Signed out on this phone and selected watch."
        refreshUiState()
    }

    fun copyText(label: String, text: String) {
        if (text.isBlank()) {
            Toast.makeText(context, "Nothing to copy", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }

    fun shareText(label: String, text: String) {
        if (text.isBlank()) {
            Toast.makeText(context, "Nothing to share", Toast.LENGTH_SHORT).show()
            return
        }
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, label)
                putExtra(Intent.EXTRA_TEXT, text)
            }
        val chooser = Intent.createChooser(shareIntent, "Share $label")
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    LaunchedEffect(lifecycleOwner, discover, library, downloads, settings, selectedNodeId, phoneMode) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                refreshUiState()
                val target = selectedNodeId
                if (!phoneMode && !transferring && target.isNotBlank() && !busy && !catalogBusy && !discover && !library && !downloads && !settings) {
                    val reply = requestWatch(context, target, WearCompanionBridge.ACTION_PLAYBACK_STATE, timeoutMs = 4_000)
                    reply?.data?.let { runCatching { JSONObject(it) }.getOrNull() }
                        ?.let { CompanionStore.savePlayback(context, target, it) }
                    refreshUiState()
                }
                delay(if (phoneMode || discover || library || downloads || settings) 15_000L else if (uiState.playback?.snapshot?.isPlaying == true) 3_000L else 10_000L)
            }
        }
    }

    LaunchedEffect(phoneMode, lifecycleOwner, phoneReload, discover, library, downloads, settings) {
        if (!phoneMode || discover || library || downloads || settings) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            phoneError = ""
            try {
                phoneRuntime.open()
                phoneProfileRequired = phoneRuntime.profiles(JSONObject()).optBoolean("selectionRequired")
                while (true) {
                    phonePlayback = phoneRuntime.playback()
                    delay(if (phonePlayback?.snapshot?.isPlaying == true) 1_000 else 2_000)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { phoneError = error.message ?: "Couldn’t open the phone player. Try again." }
        }
    }

    fun openOutput(destination: String) {
        phoneRuntime.selectOutput(destination)
        pendingOutput = null; discover = false; library = false; downloads = false
    }
    fun showOutput(destination: String) {
        viewedFrom = if (destination == viewedFrom) null else output
        openOutput(destination)
    }
    suspend fun freshWatchPlayback(): com.maxrave.common.WatchPlaybackSnapshot? {
        val node = selectedNodeId.takeIf { it.isNotBlank() } ?: return null
        val reply = requestWatch(context, node, WearCompanionBridge.ACTION_PLAYBACK_STATE, timeoutMs = 4_000) ?: return null
        if (!reply.ok || selectedNodeId != node) return null
        val data = reply.data?.let(::JSONObject) ?: return null
        CompanionStore.savePlayback(context, node, data)
        refreshUiState()
        return com.maxrave.common.decodeWatchPlayback(data)
    }
    suspend fun continuePlayback(destination: String) {
        val node = selectedNodeId
        if (node.isBlank()) { feedback = "Connect your watch to move playback between devices."; return }
        try {
            val source = if (destination == "phone") freshWatchPlayback() else phoneRuntime.playback()?.snapshot
            if (source == null || !source.hasSelectedTrack()) { showOutput(destination); return }
            if (destination == "phone" && phoneRuntime.playback()?.snapshot?.isPlaying == true) { showOutput(destination); return }
            val remote = com.maxrave.common.remoteHandoffPeer(context, node)
            val result = if (destination == "phone") phoneRuntime.transfer(remote, phoneRuntime.localPeer())
                else phoneRuntime.transfer(phoneRuntime.localPeer(), remote)
            viewedFrom = null; openOutput(destination)
            feedback = if (result.playing) "Playing on your $destination." else "Ready on your $destination."
            refreshUiState()
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { feedback = error.message ?: "Couldn’t transfer playback. Try again." }
    }
    fun chooseOutput(destination: String) {
        if (destination == output || busy || transferring || checkingOutput || receiving.isNotEmpty()) return
        val origin = output
        val node = selectedNodeId
        feedback = ""; phoneRuntime.clearTransferError(); checkingOutput = true
        scope.launch {
            try {
                // Local paused restoration only; choosing a player does not synchronize its session.
                val phone = com.maxrave.common.decodeWatchPlayback(phoneRuntime.playbackData())
                if (phoneRuntime.output.value != origin || selectedNodeId != node) return@launch
                if (destination == "phone" && phone?.isPlaying == true) { showOutput(destination); return@launch }
                val watch = freshWatchPlayback()
                if (phoneRuntime.output.value != origin || selectedNodeId != node || phoneRuntime.transferBusy.value ||
                    phoneRuntime.incomingTransfer.value.isNotEmpty()) return@launch
                val source = if (origin == "phone") phone else watch
                val target = if (destination == "phone") phone else watch
                when (playbackDeviceDecision(source, target, destination == viewedFrom)) {
                    PlaybackDeviceDecision.SHOW -> showOutput(destination)
                    PlaybackDeviceDecision.MOVE -> continuePlayback(destination)
                    PlaybackDeviceDecision.CONFIRM -> pendingOutput = destination
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { if (phoneRuntime.output.value == origin) showOutput(destination) }
            finally { checkingOutput = false }
        }
    }
    suspend fun playCatalog(item: CatalogItem, command: com.maxrave.common.CatalogCommand, downloadTarget: String) {
        if (command == com.maxrave.common.CatalogCommand.DOWNLOAD) {
            if (downloadTarget.isBlank() || downloadTarget != selectedNodeId) {
                feedback = "The watch connection changed. Check the selected watch and try again."
                return
            }
            if (phoneMode && !item.canDownloadFromPhone()) {
                feedback = "Open this playlist on the watch to download it."
                return
            }
        } else if (phoneMode) {
            if (busy || transferring) return
            busy = true
            try {
                feedback = phoneRuntime.catalogCommand(item, command)
                phonePlayback = phoneRuntime.playback()
                if (command in setOf(com.maxrave.common.CatalogCommand.PLAY, com.maxrave.common.CatalogCommand.USE_VERSION)) discover = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { feedback = error.message ?: "Couldn’t start phone playback. Try again." }
            finally { busy = false }
            return
        }
        val accepted = sendWatchAction(WearCompanionBridge.ACTION_CATALOG_COMMAND, JSONObject().put("item", item.toJson()).put("command", command.name))
        if (accepted && command == com.maxrave.common.CatalogCommand.USE_VERSION) discover = false
    }

    fun backFromSettings() {
        if (settingsPage == "watch" && watchSettingChoice != null) watchSettingChoice = null
        else if (settingsPage != "root") settingsPage = "root" else settings = false
    }
    androidx.activity.compose.BackHandler(settings) { backFromSettings() }
    var profilesOpen by remember { mutableStateOf(false) }
    val updateStore = remember { com.maxrave.common.AppUpdateStore(context.applicationContext, BuildConfig.VERSION_NAME,
        BuildConfig.VERSION_CODE.toLong(), com.maxrave.common.ReleaseApp.COMPANION) }
    var updatesOpen by remember { mutableStateOf(false) }
    var updateNotice by remember { mutableStateOf<com.maxrave.common.AppUpdate?>(null) }
    var handledPhonePlayerRequest by rememberSaveable { mutableStateOf(0) }
    fun closeExternalOverlays() {
        if (profilesOpen) { profilesOpen = false; catalogRevision++ }
        updatesOpen = false
        playlistTarget = null; shortcutTarget = null; alternatives = null; watchSettingChoice = null
        pendingOutput = null; viewedFrom = null
    }
    LaunchedEffect(phonePlayerRequests) {
        if (phonePlayerRequests > 0 && phonePlayerRequests != handledPhonePlayerRequest) {
            closeExternalOverlays()
            settings = false; discover = false; library = false; downloads = false
            handledPhonePlayerRequest = phonePlayerRequests
        }
    }
    LaunchedEffect(incomingShare, shareError) {
        if (incomingShare != null || shareError.isNotBlank()) {
            closeExternalOverlays()
            discover = true; library = false; downloads = false; settings = false
        }
    }
    LaunchedEffect(lifecycleOwner, updateStore) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            updateNotice = updateStore.automaticCheck()
        }
    }
    // Don't cover a share preview, player notification, handoff or an account choice.
    val playing = (if (phoneMode) phonePlayback else uiState.playback)?.snapshot
    if (normalLaunch && incomingShare == null && shareError.isBlank() &&
        !settings && !discover && !library && !downloads && !profilesOpen && !updatesOpen &&
        !phoneProfileRequired && pendingOutput == null && !checkingOutput && !transferring && receiving.isEmpty() &&
        playlistTarget == null && shortcutTarget == null && !busy &&
        playing?.isPlaying != true && playing?.isBuffering != true) {
        RewindInvitation()
    }
    if (updatesOpen && !profilesOpen) CompanionUpdateDialog(updateStore, updateNotice) { updatesOpen = false; updateNotice = null }

    if (profilesOpen) CompanionAccountProfiles(if (phoneMode) "phone" else selectedNodeId, request = { payload ->
        if (phoneMode) phoneRuntime.profiles(payload.apply { if (optString("operation") == "ACCOUNTS") put("refresh", true) })
        else musicTools(payload)
    }, phone = phoneMode) { profilesOpen = false; catalogRevision++ }
    playlistTarget?.let { item -> MusicTargetDialog(item, false, selectedNodeId, busy, ::musicTools) { playlistTarget = null } }
    shortcutTarget?.let { item -> MusicTargetDialog(item, true, selectedNodeId, busy, ::musicTools) { shortcutTarget = null } }
    val showDock = !settings && !WindowInsets.isImeVisible
    val screen = LocalConfiguration.current
    val compactHeader = screen.screenHeightDp < 400 || screen.screenWidthDp < 220 * screen.fontScale
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = if (compactHeader) 6.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (settings) {
                IconButton(onClick = { backFromSettings() }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back from settings", modifier = Modifier.size(22.dp))
                }
                Text(when (settingsPage) { "appearance" -> "Colours"; "phone_playback" -> "Phone playback"; "watch" -> watchSettingChoice?.title ?: "Watch settings"; else -> "Settings" },
                    modifier = Modifier.weight(1f).padding(start = 10.dp),
                    fontSize = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.5).sp)
            } else if (downloads) {
                Text("Downloads", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { settings = true }) { Icon(Icons.Rounded.Settings, "Settings") }
            } else {
                Column(Modifier.weight(1f)) {
                    Text("SimpMusic", fontSize = if (compactHeader) 24.sp else 30.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
                    if (!compactHeader) Text(if (phoneMode) "PHONE PLAYER" else "WATCH COMPANION",
                        color = Muted, fontSize = 10.sp, lineHeight = 15.sp, letterSpacing = 2.sp)
                }
                IconButton(onClick = { settings = true }) { Icon(Icons.Rounded.Settings, "Settings") }
            }
        }
        if (!settings) updateNotice?.let { available ->
            Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                CompanionUpdateNotice(available, onView = { updatesOpen = true },
                    onLater = { updateStore.later(); updateNotice = null })
            }
        }
        if (!settings) pendingOutput?.let { destination ->
            ContinuePlaybackDialog(destination, transferring, transferError.ifBlank { feedback }, onContinue = { scope.launch { continuePlayback(destination) } },
                onOpen = { showOutput(destination) }, onCancel = { if (transferring) phoneRuntime.cancelTransfer(); pendingOutput = null })
        }
        if (!settings) CompanionTabs {
            CompanionTab("Player", active = !discover && !library && !downloads) { discover = false; library = false; downloads = false }
            CompanionTab("Browse", active = discover && !library && !downloads) { discover = true; library = false; downloads = false }
            if (!phoneMode) {
                CompanionTab("Library", active = library && !downloads) { library = true; discover = false; downloads = false }
                CompanionTab("Downloads", active = downloads) { downloads = true; library = false; discover = false }
            }
        }
        if (feedback.isNotBlank()) Row(Modifier.padding(horizontal = 24.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(feedback, Modifier.weight(1f), color = Blue, fontSize = 12.sp)
            IconButton(onClick = { feedback = "" }) { Icon(Icons.Rounded.Close, "Dismiss message", Modifier.size(18.dp)) }
        }
        Box(Modifier.weight(1f)) {
            CompositionLocalProvider(LocalCompanionDockInset provides if (showDock) 86.dp else 0.dp) {
            tabState.SaveableStateProvider(if (settings) "settings" else if (downloads) "downloads:$selectedNodeId" else if (library) "library:$selectedNodeId" else if (discover) discoveryStateKey else "player:$output") {
                if (downloads && !settings) {
                    CompanionDownloads(selectedNodeId, busy || catalogBusy, ::loadDownloads, ::musicTools, onPin = { shortcutTarget = it })
                } else if (library && !settings) {
                    CompanionLibrary(selectedNodeId, busy, ::musicTools,
                        onBrowse = { library = false; discover = true },
                        onPlay = { item -> scope.launch { sendWatchAction(WearCompanionBridge.ACTION_CATALOG_COMMAND,
                            JSONObject().put("item", item.toJson()).put("command", "PLAY")) } },
                        onPin = { shortcutTarget = it }, mixStatus = ::mixStatus)
                } else if (discover && !settings) {
                    val downloadWatch = uiState.connectedNodes.firstOrNull { it.id == selectedNodeId }
                    CompanionDiscovery(
                        nodeId = if (phoneMode) "phone" else selectedNodeId,
                        watchName = if (phoneMode) "your phone" else uiState.connectedNodes.firstOrNull { it.id == selectedNodeId }?.name ?: "your watch",
                        sharedItem = incomingShare, shareError = shareError, busy = busy || transferring || receiving.isNotEmpty(),
                        load = ::loadCatalog, onShareHandled = onShareHandled,
                        onCommand = { item, command -> scope.launch {
                            playCatalog(item, command, downloadWatch?.id.orEmpty())
                        } },
                        alternatives = alternatives, onAlternativesHandled = { alternatives = null },
                        onAddToPlaylist = if (phoneMode) null else ({ playlistTarget = it }), onPin = if (phoneMode) null else ({ shortcutTarget = it }), contentRevision = libraryRevision,
                        deviceName = if (phoneMode) "phone" else "watch",
                        downloadLabel = when {
                            downloadWatch == null -> null
                            !phoneMode -> "Download"
                            uiState.connectedNodes.size == 1 -> "Download to watch"
                            else -> "Download to ${downloadWatch.name}"
                        },
                    )
                } else {
                    if (!settings && phoneMode) PhonePlayerPage(phonePlayback, busy || transferring, receiving, phoneError,
                        onAction = { payload -> scope.launch {
                            if (!busy && !transferring) {
                                busy = true
                                try { phoneRuntime.action(payload); phonePlayback = phoneRuntime.playback() }
                                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                catch (error: Exception) { feedback = error.message ?: "Couldn’t control phone playback." }
                                finally { busy = false }
                            }
                        } }, onFindVersion = { item -> alternatives = item; discover = true },
                        onBrowse = { discover = true }, onRetry = { phoneReload++ },
                        selectionRequired = phoneProfileRequired, onProfiles = { profilesOpen = true })
                    else if (settings && settingsPage == "appearance") CompanionAppearanceScreen()
                    else if (settings && settingsPage == "phone_playback") PhonePlaybackSettings()
                    else if (settings && settingsPage == "watch") {
                    val settingsNode = selectedNodeId
                    CompanionWatchSettings(settingsNode, watchSettingChoice, { watchSettingChoice = it }) { payload ->
                        val target = settingsNode
                        check(target.isNotBlank()) { "Connect your watch to change settings." }
                        check(target == selectedNodeId) { "The selected watch changed. Reload its settings." }
                        val reply = requestWatch(context, target, WearCompanionBridge.ACTION_SETTINGS, payload, 30_000)
                            ?: error("Your watch didn’t respond. Reconnect and try again.")
                        check(target == selectedNodeId) { "The selected watch changed. Reload its settings." }
                        check(reply.ok) { if (reply.message.startsWith("Unsupported action")) "Update the watch app to manage its settings here."
                            else reply.message.ifBlank { "Couldn’t save watch settings." } }
                        JSONObject(checkNotNull(reply.data))
                    }
                    }
                    else CompanionDashboard(
                        watches = uiState.connectedNodes.map { it.name },
                        selectedWatch = uiState.connectedNodes.indexOfFirst { it.id == selectedNodeId },
                        onSelectWatch = { index -> selectedNodeId = uiState.connectedNodes[index].id; scope.launch { refreshUiState() } },
                        playback = uiState.playback, busy = busy || catalogBusy || transferring, feedback = "",
                        onPlaybackAction = { payload -> scope.launch { sendWatchAction(WearCompanionBridge.ACTION_REMOTE, payload) } },
                        hasSession = uiState.hasCookie,
                        needsLogin = uiState.isSessionExpired || uiState.requiresRelogin,
                        loginReason = uiState.reloginReason,
                        diagnostics = uiState.diagnostics, response = uiState.lastResponse, logs = uiState.logs,
                        onRefresh = { scope.launch { refreshUiState() } },
                        onLogin = { context.startActivity(Intent(context, CompanionLoginRelayActivity::class.java)) },
                        onSync = { scope.launch { sendSessionToWatch() } },
                        onClearSession = { scope.launch { revokeSession(); refreshUiState() } },
                        onRemote = { command -> scope.launch {
                            sendWatchAction(WearCompanionBridge.ACTION_REMOTE, JSONObject().put("command", command))
                        } },
                        onDiagnostics = { scope.launch { sendWatchAction(WearCompanionBridge.ACTION_STATUS, JSONObject()) } },
                        onCopy = ::copyText, onShare = ::shareText,
                        onClearLogs = { CompanionStore.clearLog(context); scope.launch { refreshUiState() } },
                        onAppearance = { settingsPage = "appearance" }, onWatchSettings = { settingsPage = "watch" },
                        onPhonePlayback = { settingsPage = "phone_playback" },
                        settingsMode = settings, onProfiles = { profilesOpen = true }, onUpdates = { updateNotice = null; updatesOpen = true },
                        phoneMode = phoneMode,
                        onFindVersion = { item -> alternatives = item; discover = true; library = false; downloads = false; settings = false },
                    )
                }
            }
            }
        }
    }
    if (showDock) {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(100.dp)
            .background(Brush.verticalGradient(listOf(Ink.copy(alpha = 0f), Ink.copy(alpha = .65f)))))
        Box(Modifier.align(Alignment.BottomCenter)) {
            PlaybackDeviceDock(output, !busy && !transferring && receiving.isEmpty(), ::chooseOutput, checking = checkingOutput)
        }
    }
    }
}
