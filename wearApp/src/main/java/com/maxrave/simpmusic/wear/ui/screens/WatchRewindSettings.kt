package com.maxrave.simpmusic.wear.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.*
import com.maxrave.media3.history.ListeningHistory
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader

@Composable
internal fun WatchRewindSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val history = remember(context) { ListeningHistory.get(context) }
    val state by history.state.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = deleting) { deleting = false }
    if (deleting) {
        WearList {
            item { WearScreenHeader("Delete history?", onBack = { deleting = false }) }
            item { RewindText("This turns off Rewind and clears history for all profiles on this watch. Downloads stay saved.") }
            item { FilledTonalButton(onClick = { deleting = false }, modifier = Modifier.fillMaxWidth()) { RewindAction("Cancel") } }
            item { Button(onClick = {
                history.deleteHistory()
                deleting = false
            }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { RewindAction("Delete history") } }
        }
        return
    }
    WearList {
        item { WearScreenHeader("Rewind", onBack = onBack) }
        item { RewindText("Start now to see your top songs and artists in 0.5.0.") }
        item {
            SwitchButton(checked = state.enabled, onCheckedChange = history::setEnabled, enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(), label = { Text("Save history") })
        }
        item { RewindText("Your songs and listening times stay on this watch.") }
        if (state.error) item { RewindText("History paused. Check storage and try again.") }
        if (state.hasStore) item {
            OutlinedButton(onClick = { deleting = true }, enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()) { RewindAction("Delete history") }
        }
    }
}

@Composable
private fun RewindAction(label: String) {
    Text(label, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

@Composable
private fun RewindText(message: String) {
    Text(message, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
