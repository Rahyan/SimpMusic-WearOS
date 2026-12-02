package com.maxrave.simpmusic.wear.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.google.android.gms.wearable.Wearable
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.simpmusic.wear.auth.WearAccountManager
import com.maxrave.simpmusic.wear.ui.theme.ACCENT_PRESET_DEFAULT
import com.maxrave.simpmusic.wear.ui.theme.KEY_WEAR_ACCENT_PRESET
import com.maxrave.simpmusic.wear.ui.theme.KEY_WEAR_BATTERY_SAVER_MODE
import com.maxrave.simpmusic.wear.ui.theme.KEY_WEAR_PHONE_OFFLOAD_CONTROLS
import com.maxrave.simpmusic.wear.ui.theme.KEY_WEAR_PLAYER_STYLE
import com.maxrave.simpmusic.wear.ui.theme.WEAR_PLAYER_STYLE_DEFAULT
import com.maxrave.simpmusic.wear.ui.theme.accentPresetLabel
import com.maxrave.simpmusic.wear.ui.theme.wearPlayerStyleLabel
import com.maxrave.simpmusic.wear.ui.components.WearEmptyState
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import com.maxrave.simpmusic.wear.ui.components.WearList
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

private const val PATH_SYNC_LOGIN_FROM_PHONE = "/simpmusic/login/sync"

@Composable
fun AccountsScreen(onBack: () -> Unit, openLogin: () -> Unit, openUpdates: () -> Unit = {}) {
    var section by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val data: DataStoreManager = remember { GlobalContext.get().get() }
    val profileRequired by data.getString(com.maxrave.common.KEY_WEAR_PROFILE_SELECTION_REQUIRED)
        .collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
    androidx.compose.runtime.LaunchedEffect(profileRequired) { if (profileRequired == DataStoreManager.TRUE) section = "account" }
    val active = section
    if (active != null) {
        androidx.activity.compose.BackHandler { section = null }
        if (active == "downloads") WatchDownloadSettings { section = null }
        else AccountSettingsContent(active, onBack = { section = null }, openLogin = openLogin)
        return
    }
    WearList {
        item { WearScreenHeader("Settings", onBack = onBack) }
        listOf("appearance" to ("Appearance" to "Colours and player layout"),
            "playback" to ("Playback" to "Sound, battery and listening history"),
            "account" to ("Your account" to "Sign in, profiles and session sync"),
            "extras" to ("Optional providers" to "Spotify lyrics and canvas")).forEach { (key, labels) ->
            item {
                FilledTonalButton(onClick = { section = key }, modifier = Modifier.fillMaxWidth()) {
                    Column { Text(labels.first); Text(labels.second, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { FilledTonalButton(onClick = { section = "downloads" }, modifier = Modifier.fillMaxWidth()) { Text("Download settings") } }
        item { FilledTonalButton(onClick = openUpdates, modifier = Modifier.fillMaxWidth()) { Text("App updates") } }
    }
}

@Composable
private fun AccountSettingsContent(section: String, onBack: () -> Unit, openLogin: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val dataStoreManager: DataStoreManager = remember { GlobalContext.get().get() }
    val accountRepository: AccountRepository = remember { GlobalContext.get().get() }
    val commonRepository: CommonRepository = remember { GlobalContext.get().get() }
    val wearAccountManager =
        remember {
            WearAccountManager(
                context = context.applicationContext,
                dataStoreManager = dataStoreManager,
                accountRepository = accountRepository,
                commonRepository = commonRepository,
            )
        }

    var accountRevision by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val chooseProfile by dataStoreManager.getString(com.maxrave.common.KEY_WEAR_PROFILE_SELECTION_REQUIRED)
        .collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
    val accountsFlow =
        remember(accountRepository, accountRevision, chooseProfile) {
            accountRepository.getGoogleAccounts().map { com.maxrave.simpmusic.wear.auth.uniqueAccountProfiles(it.orEmpty()) }
        }
    val accounts by accountsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val loggedIn =
        dataStoreManager.loggedIn.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val proxyFallbackEnabled =
        dataStoreManager.streamProxyFallback.collectAsStateWithLifecycle(initialValue = DataStoreManager.TRUE).value ==
            DataStoreManager.TRUE
    val explicitContentEnabled =
        dataStoreManager.explicitContentEnabled.collectAsStateWithLifecycle(initialValue = DataStoreManager.TRUE).value ==
            DataStoreManager.TRUE
    val normalizeVolumeEnabled =
        dataStoreManager.normalizeVolume.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val skipSilentEnabled =
        dataStoreManager.skipSilent.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val saveRecentQueueEnabled =
        dataStoreManager.saveRecentSongAndQueue.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val endlessQueueEnabled =
        dataStoreManager.endlessQueue.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val restorePlaybackStateEnabled =
        dataStoreManager.saveStateOfPlayback.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val sendBackToGoogleEnabled =
        dataStoreManager.sendBackToGoogle.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val sponsorBlockEnabled =
        dataStoreManager.sponsorBlockEnabled.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val preferVideoEnabled =
        dataStoreManager.watchVideoInsteadOfPlayingAudio.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val killServiceOnExitEnabled =
        dataStoreManager.killServiceOnExit.collectAsStateWithLifecycle(initialValue = DataStoreManager.TRUE).value ==
            DataStoreManager.TRUE
    val spotifyLyricsEnabled =
        dataStoreManager.spotifyLyrics.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val spotifyCanvasEnabled =
        dataStoreManager.spotifyCanvas.collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE).value ==
            DataStoreManager.TRUE
    val spotifySpdc =
        dataStoreManager.spdc.collectAsStateWithLifecycle(initialValue = "").value
    val spotifyLinked = spotifySpdc.isNotBlank()
    val accentPreset =
        dataStoreManager.getString(KEY_WEAR_ACCENT_PRESET)
            .collectAsStateWithLifecycle(initialValue = ACCENT_PRESET_DEFAULT)
            .value ?: ACCENT_PRESET_DEFAULT
    val playerStyle =
        dataStoreManager.getString(KEY_WEAR_PLAYER_STYLE)
            .collectAsStateWithLifecycle(initialValue = WEAR_PLAYER_STYLE_DEFAULT)
            .value ?: WEAR_PLAYER_STYLE_DEFAULT
    val wearBatterySaverEnabled =
        dataStoreManager.getString(KEY_WEAR_BATTERY_SAVER_MODE)
            .collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
            .value == DataStoreManager.TRUE
    val phoneOffloadEnabled =
        dataStoreManager.getString(KEY_WEAR_PHONE_OFFLOAD_CONTROLS)
            .collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
            .value == DataStoreManager.TRUE

    fun requestPhoneSync() {
        val appCtx = context.applicationContext
        val nodeClient = Wearable.getNodeClient(appCtx)
        val messageClient = Wearable.getMessageClient(appCtx)
        nodeClient.connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    Toast.makeText(context, "No connected phone", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                nodes.forEach { node ->
                    messageClient.sendMessage(node.id, PATH_SYNC_LOGIN_FROM_PHONE, ByteArray(0))
                }
                Toast.makeText(context, "Requested phone session sync", Toast.LENGTH_SHORT).show()
            }.addOnFailureListener {
                Toast.makeText(context, "Failed to contact phone", Toast.LENGTH_SHORT).show()
            }
    }

    var choice by remember { androidx.compose.runtime.mutableStateOf<com.maxrave.common.WatchSetting?>(null) }
    choice?.let { selected ->
        WatchChoiceScreen(selected, onBack = { choice = null })
        return
    }
    WearList {
        item { WearScreenHeader(when (section) { "appearance" -> "Appearance"; "playback" -> "Playback";
            "extras" -> "Optional providers"; else -> "Your account" }, onBack = onBack) }
        if (section == "account") {
        if (chooseProfile == DataStoreManager.TRUE) {
            item { Text("Choose your YouTube profile", style = MaterialTheme.typography.titleMedium) }
            item { Text("Google sign-in can include personal and branded profiles. Choose the one with your music library.", style = MaterialTheme.typography.bodySmall) }
            items(accounts.size) { index ->
                val account = accounts[index]
                FilledTonalButton(onClick = { scope.launch { wearAccountManager.setUsedAccount(account); accountRevision++ } }, modifier = Modifier.fillMaxWidth()) {
                    Column { Text(account.name); Text(com.maxrave.common.profileIdentifier(account.email), style = MaterialTheme.typography.bodySmall) }
                }
            }
        }

        if (loggedIn || accounts.isNotEmpty()) item {
            FilledTonalButton(onClick = { scope.launch {
                wearAccountManager.logOutAll()
                Toast.makeText(context, "Signed out", Toast.LENGTH_SHORT).show()
            } }, modifier = Modifier.fillMaxWidth()) { Text("Sign out") }
        }

        item {
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (loggedIn) "Signed in" else "Guest",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClick = { requestPhoneSync() })
                        .settingCardModifier(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Sync,
                    contentDescription = "Sync phone session",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sync session from phone",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "Use your phone account on this watch",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        }
        if (section == "appearance") {

        item {
            FilledTonalButton(onClick = { choice = com.maxrave.common.WatchSetting.COLOURS }, modifier = Modifier.fillMaxWidth()) {
                Column { Text("Watch colours"); Text(accentPresetLabel(accentPreset), style = MaterialTheme.typography.bodySmall) }
            }
        }
        item {
            FilledTonalButton(onClick = { choice = com.maxrave.common.WatchSetting.PLAYER }, modifier = Modifier.fillMaxWidth()) {
                Column { Text("Player layout"); Text(wearPlayerStyleLabel(playerStyle), style = MaterialTheme.typography.bodySmall) }
            }
        }
        item {
            FilledTonalButton(onClick = { choice = com.maxrave.common.WatchSetting.VOLUME }, modifier = Modifier.fillMaxWidth()) {
                Text("Volume steps")
            }
        }

        }
        if (section == "account") {

        if (accounts.isEmpty()) {
            item {
                WearEmptyState(
                    title = "No accounts yet.",
                    hint = "Tap Add account to sign in.",
                )
            }
        } else {
            items(accounts.size) { index ->
                val acc = accounts[index]
                val title = buildString {
                    if (acc.isUsed) append("In use: ")
                    append(acc.name)
                }
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    wearAccountManager.setUsedAccount(acc)
                                    accountRevision++
                                    Toast.makeText(context, "Switched account", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .settingCardModifier(),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = com.maxrave.common.profileIdentifier(acc.email),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClick = openLogin)
                        .settingCardModifier(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = "Add account",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    text = "Add account",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        }
        if (section == "playback") {

        item {
            SettingToggleRow(
                title = "Wear battery saver",
                subtitle = "Reduce visuals and lyric update work to save battery.",
                enabled = wearBatterySaverEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.putString(
                            KEY_WEAR_BATTERY_SAVER_MODE,
                            if (wearBatterySaverEnabled) DataStoreManager.FALSE else DataStoreManager.TRUE,
                        )
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Auto offload to phone",
                subtitle = "Route play/next/previous to phone when connected (override in player).",
                enabled = phoneOffloadEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.putString(
                            KEY_WEAR_PHONE_OFFLOAD_CONTROLS,
                            if (phoneOffloadEnabled) DataStoreManager.FALSE else DataStoreManager.TRUE,
                        )
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Proxy stream fallback",
                subtitle = "Use proxy instances when direct clients fail.",
                enabled = proxyFallbackEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setStreamProxyFallback(!proxyFallbackEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Explicit content",
                subtitle = "Allow explicit tracks in results.",
                enabled = explicitContentEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setExplicitContentEnabled(!explicitContentEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Normalize volume",
                subtitle = "Keep loudness more consistent.",
                enabled = normalizeVolumeEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setNormalizeVolume(!normalizeVolumeEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Skip silence",
                subtitle = "Skip detected silent segments.",
                enabled = skipSilentEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSkipSilent(!skipSilentEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Restore playback state",
                subtitle = "Resume playback state after app restart.",
                enabled = restorePlaybackStateEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSaveStateOfPlayback(!restorePlaybackStateEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Save recent queue",
                subtitle = "Remember recent track + queue on watch.",
                enabled = saveRecentQueueEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSaveRecentSongAndQueue(!saveRecentQueueEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Endless queue",
                subtitle = "Auto-extend queue with related tracks.",
                enabled = endlessQueueEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setEndlessQueue(!endlessQueueEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Report playback",
                subtitle = "Send listening-time updates to YouTube.",
                enabled = sendBackToGoogleEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSendBackToGoogle(!sendBackToGoogleEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "SponsorBlock",
                subtitle = "Skip community-marked sponsored segments when available.",
                enabled = sponsorBlockEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSponsorBlockEnabled(!sponsorBlockEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Prefer video over audio",
                subtitle = "Use video stream path instead of pure audio when possible.",
                enabled = preferVideoEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setWatchVideoInsteadOfPlayingAudio(!preferVideoEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Kill service on exit",
                subtitle = "Stop background player service when app exits.",
                enabled = killServiceOnExitEnabled,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setKillServiceOnExit(!killServiceOnExitEnabled)
                    }
                },
            )
        }

        }
        if (section == "extras") {

        item {
            Text(
                text = if (spotifyLinked) "Spotify account linked" else "Spotify not linked (use phone app)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            SettingToggleRow(
                title = "Spotify lyrics",
                subtitle =
                    if (spotifyLinked) {
                        "Enable Spotify lyrics provider fallback."
                    } else {
                        "Requires Spotify login in phone app first."
                    },
                enabled = spotifyLyricsEnabled,
                isInteractive = spotifyLinked,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSpotifyLyrics(!spotifyLyricsEnabled)
                    }
                },
            )
        }

        item {
            SettingToggleRow(
                title = "Spotify canvas",
                subtitle =
                    if (spotifyLinked) {
                        "Enable Spotify canvas artwork support."
                    } else {
                        "Requires Spotify login in phone app first."
                    },
                enabled = spotifyCanvasEnabled,
                isInteractive = spotifyLinked,
                onToggle = {
                    scope.launch {
                        dataStoreManager.setSpotifyCanvas(!spotifyCanvasEnabled)
                    }
                },
            )
        }

        }

    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    isInteractive: Boolean = true,
    onToggle: () -> Unit,
) {
    androidx.wear.compose.material3.SwitchButton(
        checked = enabled,
        enabled = isInteractive,
        onCheckedChange = { onToggle() },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(title, style = MaterialTheme.typography.bodyMedium) },
        secondaryLabel = { Text(if (isInteractive) subtitle else "Unavailable. $subtitle",
            style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) },
    )
}

private fun Modifier.settingCardModifier(): Modifier =
    composed {
        this
            .background(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                shape = RoundedCornerShape(16.dp),
            ).border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                shape = RoundedCornerShape(16.dp),
            ).padding(horizontal = 10.dp, vertical = 10.dp)
    }
