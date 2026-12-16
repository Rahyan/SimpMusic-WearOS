package com.maxrave.simpmusic.companion

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.common.*
import kotlinx.coroutines.launch

@Composable
internal fun CompanionUpdateNotice(update: AppUpdate, onView: () -> Unit, onLater: () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Update available", color = Electric, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text("SimpMusic ${update.version}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Action("View update", Modifier.weight(1f), primary = true, compact = true, onClick = onView)
                TextButton(onClick = onLater) { Text("Later") }
            }
        }
    }
}

@Composable
internal fun CompanionUpdateDialog(store: AppUpdateStore, initial: AppUpdate?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var automatic by remember { mutableStateOf(store.automaticEnabled()) }
    var betas by remember { mutableStateOf(store.includeBetas()) }
    suspend fun check() {
        busy = true
        try { val result = store.check(); update = result.update
            message = result.error ?: if (result.update == null) "You’re up to date." else ""
        } finally { busy = false }
    }
    LaunchedEffect(Unit) { if (initial == null) check() }
    fun later() { if (update != null) store.later(); onClose() }
    CompanionSettingsPage("App updates", ::later) {
        val available = update
        if (available != null) {
            Text("Update available", color = Electric, fontSize = 13.sp)
            Text("SimpMusic ${available.version}", fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold)
            Text("Get the APKs and installation instructions from the release page.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            Action("Open downloads", Modifier.fillMaxWidth(), primary = true) {
                if (validReleasePage(available.page, available.tag)) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(available.page))) }
                        .onSuccess { store.later(); onClose() }.onFailure { message = "Couldn’t open your browser." }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TextButton(onClick = ::later) { Text("Later") }
                TextButton(onClick = { store.skip(available); onClose() }) { Text("Skip release") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotBlank()) Text(message, fontSize = 16.sp)
        Text("Installed: ${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 13.sp)
        Row(Modifier.fillMaxWidth().toggleable(automatic, role = Role.Switch,
            onValueChange = { automatic = it; store.setAutomatic(it) }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Automatic checks", fontSize = 15.sp)
                Text("Once a day when you open the app.", color = Muted, fontSize = 12.sp)
            }
            SettingsSwitch(automatic)
        }
        Row(Modifier.fillMaxWidth().toggleable(betas, enabled = !busy, role = Role.Switch,
            onValueChange = {
                betas = it
                store.setIncludeBetas(it)
                update = null
                message = ""
                scope.launch { check() }
            }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Include beta releases", fontSize = 15.sp)
                Text("Get early versions on this phone. They may have bugs.", color = Muted, fontSize = 12.sp)
            }
            SettingsSwitch(betas)
        }
        TextButton(enabled = !busy, onClick = { scope.launch { check() } }, contentPadding = PaddingValues(0.dp)) { Text("Check now") }
    }
}
