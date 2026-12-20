package com.maxrave.simpmusic.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.media3.history.ListeningHistory

@Composable
internal fun RewindSetting() {
    val context = LocalContext.current
    val history = remember(context) { ListeningHistory.get(context) }
    val state by history.state.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val subtitle = when {
        state.error -> "Check listening history"
        state.busy -> "Listening history"
        state.enabled -> "Saving listening history on this phone"
        else -> "Listening history is off on this phone"
    }
    SettingsLink("Rewind", subtitle, onClick = { open = true })
    if (!open) return
    if (deleting) {
        CompanionDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete Rewind history?") },
            text = { Text("This turns off Rewind and permanently deletes listening history for all profiles on this phone. Your downloads and watch history stay untouched.") },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
            confirmButton = {
                Action("Delete history", primary = true, enabled = !state.busy) {
                    history.deleteHistory()
                    deleting = false
                }
            },
        )
        return
    }
    CompanionDialog(
        onDismissRequest = { open = false },
        title = { Text("Rewind") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Start saving now to see your top songs, artists and listening time when Rewind arrives in 0.5.0.")
                Row(Modifier.fillMaxWidth().toggleable(state.enabled, enabled = !state.busy,
                    role = Role.Switch, onValueChange = history::setEnabled),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Save listening history", Modifier.weight(1f), fontSize = 15.sp)
                    SettingsSwitch(state.enabled, !state.busy)
                }
                Text("Songs, play times and listening duration stay on this phone. To include watch playback, turn on Rewind in the watch settings too.",
                    color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
                if (state.error) Text("History paused. Check your storage and try again.", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            if (state.hasStore) TextButton(onClick = { deleting = true }, enabled = !state.busy) {
                Text("Delete history", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { Action("Done", primary = true) { open = false } },
    )
}
