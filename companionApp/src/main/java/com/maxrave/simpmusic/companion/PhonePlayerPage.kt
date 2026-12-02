package com.maxrave.simpmusic.companion

import androidx.compose.foundation.layout.*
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

@Composable
internal fun PlaybackDeviceBar(output: String, enabled: Boolean, onChoose: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("Watch", Modifier.weight(1f), primary = output == "watch", compact = true, enabled = enabled) { onChoose("watch") }
        Action("Phone", Modifier.weight(1f), primary = output == "phone", compact = true, enabled = enabled) { onChoose("phone") }
    }
}

@Composable
internal fun ContinuePlaybackCard(destination: String, busy: Boolean, onContinue: () -> Unit, onOpen: () -> Unit, onCancel: () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Continue on your $destination?", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Text("Move your queue and playback position, or open the other player without moving anything.", color = Muted, fontSize = 12.sp)
            Action(if (busy) "Preparing playback…" else "Continue on $destination", Modifier.fillMaxWidth(), primary = true, enabled = !busy, onClick = onContinue)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Open $destination player", Modifier.weight(1f), compact = true, enabled = !busy, onClick = onOpen)
                TextButton(onClick = onCancel) { Text("Cancel") }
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 18.dp),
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
