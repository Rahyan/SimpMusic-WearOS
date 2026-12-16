package com.maxrave.simpmusic.wear.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.*
import androidx.wear.remote.interactions.RemoteActivityHelper
import com.maxrave.common.*
import com.maxrave.simpmusic.wear.BuildConfig
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun rememberWatchUpdates(): AppUpdateStore {
    val context = LocalContext.current
    return remember {
        AppUpdateStore(context.applicationContext, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(),
            ReleaseApp.WATCH, canUseNetwork = { !WatchOfflinePolicy.enabled })
    }
}

private enum class PhoneHandoffState { READY, OPENING, OPENED, FAILED }

/** Shared by the prompt and settings; the only external action is opening our release page. */
private class UpdatePhoneHandoff(private val context: Context, private val store: AppUpdateStore) {
    var state by mutableStateOf(PhoneHandoffState.READY)
        private set

    fun open(available: AppUpdate?) {
        if (state == PhoneHandoffState.OPENING) return
        val page = available?.page ?: ForkReleases.PAGE_URL
        if (available != null && !validReleasePage(page, available.tag)) return
        state = PhoneHandoffState.OPENING
        try {
            val executor = ContextCompat.getMainExecutor(context)
            val future = RemoteActivityHelper(context, executor).startRemoteActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(page)).addCategory(Intent.CATEGORY_BROWSABLE))
            future.addListener({
                state = runCatching { future.get() }.fold(
                    onSuccess = {
                        if (available != null) store.later()
                        PhoneHandoffState.OPENED
                    },
                    onFailure = { PhoneHandoffState.FAILED },
                )
            }, executor)
        } catch (_: Exception) {
            state = PhoneHandoffState.FAILED
        }
    }
}

@Composable
private fun rememberUpdateHandoff(store: AppUpdateStore): UpdatePhoneHandoff {
    val context = LocalContext.current.applicationContext
    return remember(context, store) { UpdatePhoneHandoff(context, store) }
}

@Composable
internal fun WatchUpdateDialog(update: AppUpdate, store: AppUpdateStore, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = { store.later(); onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            AppScaffold(timeText = { TimeText() }) {
                WatchUpdatePrompt(update, store, onClose)
            }
        }
    }
}

/** A decision fits on the round screen; persistent preferences belong in App updates settings. */
@Composable
private fun WatchUpdatePrompt(update: AppUpdate, store: AppUpdateStore, onClose: () -> Unit) {
    val handoff = rememberUpdateHandoff(store)
    val busy = handoff.state == PhoneHandoffState.OPENING
    val close = rememberUpdatedState(onClose)
    LaunchedEffect(handoff.state) {
        if (handoff.state == PhoneHandoffState.OPENED) {
            delay(1_500)
            close.value()
        }
    }
    if (handoff.state == PhoneHandoffState.OPENED) {
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            UpdateBadge(phone = true, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(10.dp))
            Text("Check your phone", fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text("Downloads are open", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        return
    }
    // Scrolling remains available for large fonts and smaller watches; the normal prompt needs no swipe.
    WearList(
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 27.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        showClockScrim = false,
        showScrollIndicator = false,
    ) {
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                UpdateBadge(modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(4.dp))
                Text("Update ready", fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(2.dp))
                Text("v${update.version.removePrefix("v")}", fontSize = 12.sp, lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                if (handoff.state == PhoneHandoffState.FAILED) {
                    Spacer(Modifier.height(6.dp))
                    Text("Couldn’t reach your phone. Connect it and try again.", style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = { handoff.open(update) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(contentColor =
                        if (MaterialTheme.colorScheme.primary.luminance() > .179f) Color.Black else Color.White),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                        if (busy) CircularProgressIndicator(Modifier.size(16.dp))
                        else Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(18.dp))
                        Text(if (busy) "Opening…" else "Open on phone", fontSize = 13.sp, lineHeight = 17.sp,
                            fontWeight = FontWeight.Medium)
                    }
                }
                Row(Modifier.fillMaxWidth(.94f).heightIn(min = 44.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PromptTextAction("Later", { store.later(); onClose() }, Modifier.weight(1f))
                    PromptTextAction("Skip release", { store.skip(update); onClose() }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PromptTextAction(label: String, onClick: () -> Unit, modifier: Modifier) {
    Box(modifier.heightIn(min = 44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
        .padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UpdateBadge(modifier: Modifier = Modifier, phone: Boolean = false, current: Boolean = false) {
    Box(modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .14f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(when { phone -> Icons.Rounded.PhoneAndroid; current -> Icons.Rounded.Check; else -> Icons.Rounded.SystemUpdateAlt },
            contentDescription = null, modifier = Modifier.fillMaxSize(.62f), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun UpdatesScreen(onBack: () -> Unit) {
    val store = rememberWatchUpdates()
    val scope = rememberCoroutineScope()
    val handoff = rememberUpdateHandoff(store)
    var update by remember { mutableStateOf<AppUpdate?>(null) }
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var automatic by remember { mutableStateOf(store.automaticEnabled()) }
    var betas by remember { mutableStateOf(store.includeBetas()) }
    var showPrompt by remember { mutableStateOf(false) }
    suspend fun check() {
        checking = true
        try {
            val result = store.check()
            update = result.update
            message = result.error.orEmpty()
            showPrompt = result.update != null
        } finally { checking = false }
    }
    LaunchedEffect(Unit) { check() }
    if (showPrompt) update?.let { available -> WatchUpdateDialog(available, store) { showPrompt = false } }
    WearList {
        item { WearScreenHeader("App updates", onBack = onBack) }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                UpdateBadge(modifier = Modifier.size(28.dp), current = !checking && message.isEmpty() && update == null)
                Spacer(Modifier.height(8.dp))
                Text(when {
                    checking -> "Checking…"
                    message.isNotEmpty() -> "Check unavailable"
                    update != null -> "Update ready"
                    else -> "You’re up to date"
                }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(update?.let { "v${it.version}" } ?: "Installed: ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            }
        }
        update?.let { item {
            Button(onClick = { showPrompt = true }, modifier = Modifier.fillMaxWidth()) { Text("View update") }
        } }
        item {
            OutlinedButton(enabled = !checking, modifier = Modifier.fillMaxWidth(), onClick = { scope.launch { check() } }) {
                Text("Check now")
            }
        }
        item {
            SwitchButton(
                checked = automatic,
                onCheckedChange = { automatic = it; store.setAutomatic(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Automatic checks") },
                secondaryLabel = { Text("Once a day when you open the app.") },
            )
        }
        item {
            SwitchButton(
                checked = betas,
                enabled = !checking,
                onCheckedChange = {
                    betas = it
                    store.setIncludeBetas(it)
                    update = null
                    scope.launch { check() }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Include betas") },
                secondaryLabel = { Text("Early releases may have bugs.") },
            )
        }
        item {
            TextButton(enabled = handoff.state != PhoneHandoffState.OPENING, modifier = Modifier.fillMaxWidth(),
                onClick = { handoff.open(null) }) { Text("Downloads on phone") }
        }
        if (handoff.state != PhoneHandoffState.READY) item {
            Text(when (handoff.state) {
                PhoneHandoffState.OPENING -> "Opening on your phone…"
                PhoneHandoffState.OPENED -> "Opened on your phone."
                else -> "Couldn’t reach your phone. Connect it and try again."
            }, style = MaterialTheme.typography.bodySmall)
        }
    }
}
