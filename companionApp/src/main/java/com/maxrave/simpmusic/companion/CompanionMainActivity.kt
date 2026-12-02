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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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

    private fun receiveShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        incomingShare = parseMusicShareLink(runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull().orEmpty())
        shareError = if (incomingShare == null) "Share a YouTube or YouTube Music song or playlist link." else ""
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receiveShare(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            CompanionTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
                    CompanionHomeScreen(incomingShare, shareError) { incomingShare = null; shareError = "" }
                }
            }
        }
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
private fun CompanionHomeScreen(incomingShare: CatalogItem?, shareError: String, onShareHandled: () -> Unit) {
    SyncCompanionPalette()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var uiState by remember { mutableStateOf(CompanionUiState(
        sessionSavedAt = CompanionStore.getSessionState(context).savedAtMillis,
    )) }
    var selectedNodeId by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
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
    val discoveryStateKey = "discovery:${uiState.sessionSavedAt}:$catalogRevision"
    var previousDiscoveryKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(discoveryStateKey) {
        previousDiscoveryKey?.takeIf { it != discoveryStateKey }?.let(tabState::removeState)
        previousDiscoveryKey = discoveryStateKey
    }
    LaunchedEffect(incomingShare, shareError) {
        if (incomingShare != null || shareError.isNotBlank()) { discover = true; library = false; downloads = false; settings = false }
    }
    LaunchedEffect(selectedNodeId) {
        playlistTarget = null; shortcutTarget = null; alternatives = null; watchSettingChoice = null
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
            val result = requestMusicTools(payload, target, 35_000)
            if (payload.optString("operation") !in listOf("PLAYLISTS", "PLAYLIST", "SHORTCUTS", "MIXES", "DOWNLOADS", "DOWNLOAD_VERSIONS")) libraryRevision++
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

    LaunchedEffect(lifecycleOwner, discover, library, downloads, settings, selectedNodeId) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                refreshUiState()
                val target = selectedNodeId
                if (target.isNotBlank() && !busy && !catalogBusy && !discover && !library && !downloads && !settings) {
                    val reply = requestWatch(context, target, WearCompanionBridge.ACTION_PLAYBACK_STATE, timeoutMs = 4_000)
                    reply?.data?.let { runCatching { JSONObject(it) }.getOrNull() }
                        ?.let { CompanionStore.savePlayback(context, target, it) }
                    refreshUiState()
                }
                delay(if (discover || library || downloads || settings) 15_000L else if (uiState.playback?.snapshot?.isPlaying == true) 3_000L else 10_000L)
            }
        }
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
    LaunchedEffect(lifecycleOwner, updateStore) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            updateNotice = updateStore.automaticCheck()
        }
    }
    if (updatesOpen && !profilesOpen) CompanionUpdateDialog(updateStore, updateNotice) { updatesOpen = false; updateNotice = null }

    if (profilesOpen) CompanionAccountProfiles(selectedNodeId, ::musicTools) { profilesOpen = false }
    playlistTarget?.let { item -> MusicTargetDialog(item, false, selectedNodeId, busy, ::musicTools) { playlistTarget = null } }
    shortcutTarget?.let { item -> MusicTargetDialog(item, true, selectedNodeId, busy, ::musicTools) { shortcutTarget = null } }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (settings) {
                IconButton(onClick = { backFromSettings() }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back from settings", modifier = Modifier.size(22.dp))
                }
                Text(when (settingsPage) { "appearance" -> "Colours"; "watch" -> watchSettingChoice?.title ?: "Watch settings"; else -> "Settings" },
                    modifier = Modifier.weight(1f).padding(start = 10.dp),
                    fontSize = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.5).sp)
            } else if (downloads) {
                Text("Downloads", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { settings = true }) { Icon(Icons.Rounded.Settings, "Settings") }
            } else {
            Column(Modifier.weight(1f)) {
                Text("SimpMusic", fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp)
                Text("WATCH COMPANION", color = Muted, fontSize = 10.sp, letterSpacing = 2.sp)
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
        if (!settings) Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Watch", Modifier.weight(1f), primary = !discover && !library && !downloads, compact = true) { discover = false; library = false; downloads = false }
            Action("Browse", Modifier.weight(1f), primary = discover && !library && !downloads, compact = true) { discover = true; library = false; downloads = false }
            Action("Library", Modifier.weight(1f), primary = library && !downloads, compact = true) { library = true; discover = false; downloads = false }
            Action("Downloads", Modifier.weight(1f), primary = downloads, compact = true) { downloads = true; library = false; discover = false }
        }
        if (feedback.isNotBlank()) Row(Modifier.padding(horizontal = 24.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(feedback, Modifier.weight(1f), color = Blue, fontSize = 12.sp)
            IconButton(onClick = { feedback = "" }) { Icon(Icons.Rounded.Close, "Dismiss message", Modifier.size(18.dp)) }
        }
        Box(Modifier.weight(1f)) {
            tabState.SaveableStateProvider(if (settings) "settings" else if (downloads) "downloads:$selectedNodeId" else if (library) "library:$selectedNodeId" else if (discover) discoveryStateKey else "watch") {
                if (downloads && !settings) {
                    CompanionDownloads(selectedNodeId, busy || catalogBusy, ::loadDownloads, ::musicTools, onPin = { shortcutTarget = it })
                } else if (library && !settings) {
                    CompanionLibrary(selectedNodeId, busy, ::musicTools,
                        onBrowse = { library = false; discover = true },
                        onPlay = { item -> scope.launch { sendWatchAction(WearCompanionBridge.ACTION_CATALOG_COMMAND,
                            JSONObject().put("item", item.toJson()).put("command", "PLAY")) } },
                        onPin = { shortcutTarget = it }, mixStatus = ::mixStatus)
                } else if (discover && !settings) {
                    CompanionDiscovery(
                        nodeId = selectedNodeId,
                        watchName = uiState.connectedNodes.firstOrNull { it.id == selectedNodeId }?.name ?: "your watch",
                        sharedItem = incomingShare, shareError = shareError, busy = busy,
                        load = ::loadCatalog, onShareHandled = onShareHandled,
                        onCommand = { item, command -> scope.launch {
                            val accepted = sendWatchAction(WearCompanionBridge.ACTION_CATALOG_COMMAND,
                                JSONObject().put("item", item.toJson()).put("command", command.name))
                            if (accepted && command == com.maxrave.common.CatalogCommand.USE_VERSION) discover = false
                        } },
                        alternatives = alternatives, onAlternativesHandled = { alternatives = null },
                        onAddToPlaylist = { playlistTarget = it }, onPin = { shortcutTarget = it }, contentRevision = libraryRevision,
                    )
                } else {
                    if (settings && settingsPage == "appearance") CompanionAppearanceScreen()
                    else if (settings && settingsPage == "watch") CompanionWatchSettings(selectedNodeId, watchSettingChoice, { watchSettingChoice = it }) { payload ->
                        val target = selectedNodeId
                        check(target.isNotBlank()) { "Connect your watch to change settings." }
                        val reply = requestWatch(context, target, WearCompanionBridge.ACTION_SETTINGS, payload, 30_000)
                            ?: error("Your watch didn’t respond. Reconnect and try again.")
                        check(target == selectedNodeId) { "The selected watch changed. Reload its settings." }
                        check(reply.ok) { if (reply.message.startsWith("Unsupported action")) "Update the watch app to manage its settings here."
                            else reply.message.ifBlank { "Couldn’t save watch settings." } }
                        JSONObject(checkNotNull(reply.data))
                    }
                    else CompanionDashboard(
                        watches = uiState.connectedNodes.map { it.name },
                        selectedWatch = uiState.connectedNodes.indexOfFirst { it.id == selectedNodeId },
                        onSelectWatch = { index -> selectedNodeId = uiState.connectedNodes[index].id; scope.launch { refreshUiState() } },
                        playback = uiState.playback, busy = busy || catalogBusy, feedback = "",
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
                        settingsMode = settings, onProfiles = { profilesOpen = true }, onUpdates = { updateNotice = null; updatesOpen = true },
                        onFindVersion = { item -> alternatives = item; discover = true; library = false; downloads = false; settings = false },
                    )
                }
            }
        }
    }
}
