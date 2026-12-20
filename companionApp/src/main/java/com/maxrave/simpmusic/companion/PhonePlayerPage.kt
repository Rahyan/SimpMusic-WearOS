package com.maxrave.simpmusic.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.common.CatalogItem
import com.maxrave.simpmusic.companion.bridge.ReceivedWatchPlayback
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackDeviceDock(output: String, enabled: Boolean, onChoose: (String) -> Unit, checking: Boolean = false) {
    if (WindowInsets.isImeVisible) return
    Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center) {
        Surface(color = Panel, shape = RoundedCornerShape(16.dp), shadowElevation = 8.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .6f)),
            modifier = Modifier.widthIn(max = 340.dp).fillMaxWidth()) {
            Box {
            Row(Modifier.padding(5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("watch" to Icons.Rounded.Watch, "phone" to Icons.Rounded.Smartphone).forEach { (device, icon) ->
                    val selected = output == device
                    val tint = (if (selected) Electric else Muted).copy(alpha = if (enabled) 1f else .45f)
                    Row(Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(11.dp))
                        .background(if (selected) Electric.copy(alpha = .12f) else Color.Transparent)
                        .selectable(selected, enabled = enabled && !checking, role = Role.Tab, onClick = { onChoose(device) })
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally)) {
                        Icon(icon, null, tint = tint, modifier = Modifier.size(21.dp))
                        Text(if (device == "watch") "Watch" else "Phone", color = tint, fontSize = 14.sp,
                            lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (checking) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp), color = Electric)
            }
        }
    }
}

@Composable
internal fun ContinuePlaybackDialog(destination: String, busy: Boolean, error: String,
    onContinue: () -> Unit, onOpen: () -> Unit, onCancel: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = !busy, dismissOnBackPress = !busy)) {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Surface(color = Panel, shape = RoundedCornerShape(16.dp), shadowElevation = 12.dp,
                border = BorderStroke(1.dp, Color.White.copy(alpha = .08f)),
                modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth()) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(if (destination == "watch") Icons.Rounded.Watch else Icons.Rounded.Smartphone,
                            null, tint = Electric, modifier = Modifier.size(24.dp))
                        Text("Move playback to your $destination?", fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp, lineHeight = 23.sp, modifier = Modifier.weight(1f))
                    }
                    Text(if (busy) "Getting the other player ready…" else
                        "Move this queue and keep your place, or leave playback where it is and show the $destination player.",
                        color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Electric)
                    if (error.isNotBlank() && !busy) Text(error, color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp, lineHeight = 18.sp)
                    Action(if (busy) "Moving playback…" else "Move to $destination",
                        Modifier.fillMaxWidth(), primary = true, enabled = !busy, onClick = onContinue)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("Show $destination player", Modifier.weight(1f), compact = true,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, enabled = !busy, onClick = onOpen)
                        Action("Cancel", Modifier.weight(1f), compact = true, onClick = onCancel)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhonePlayerPage(
    playback: ReceivedWatchPlayback?, busy: Boolean, incoming: String, error: String,
    onAction: (JSONObject) -> Unit, onFindVersion: (CatalogItem) -> Unit, onBrowse: () -> Unit,
    onRetry: () -> Unit, selectionRequired: Boolean, onProfiles: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 18.dp + LocalCompanionDockInset.current),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (incoming.isNotBlank()) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(incoming, color = Muted, fontSize = 13.sp)
        }
        if (error.isNotBlank()) {
            Text(error, color = MaterialTheme.colorScheme.error)
            Action("Try again", Modifier.fillMaxWidth(), enabled = !busy, onClick = onRetry)
        } else if (playback == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Opening the phone player…", color = Muted, fontSize = 13.sp)
        }
        if (selectionRequired) {
            Text("Choose which YouTube profile to use on this phone. Guest playback remains available.", color = Muted, fontSize = 13.sp)
            Action("Choose phone profile", Modifier.fillMaxWidth(), enabled = !busy, onClick = onProfiles)
        }
        CompanionPlayer(playback, connected = playback != null, busy = busy || incoming.isNotEmpty(), onAction = onAction,
            onFindVersion = onFindVersion, deviceName = "phone", showOfflineQueue = false)
        if (playback?.snapshot?.queueSize == 0) Action("Browse music", Modifier.fillMaxWidth(), primary = true, enabled = !busy, onClick = onBrowse)
    }
}
