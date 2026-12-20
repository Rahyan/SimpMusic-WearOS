package com.maxrave.simpmusic.wear.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.*
import com.maxrave.media3.history.ListeningHistory
import com.maxrave.media3.history.ListeningHistoryState
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader

@Composable
internal fun WatchRewindInvitation(history: ListeningHistory, state: ListeningHistoryState) {
    // Use the Wear overlay so swiping it away goes through the same opt-out path as Back.
    Dialog(
        visible = true,
        onDismissRequest = history::dismissInvitation,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !state.busy),
    ) {
        // A rotary-focused list otherwise consumes the first hardware Back press.
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).onPreviewKeyEvent {
            if (it.key != Key.Back) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyUp) history.dismissInvitation()
            true
        }) {
            AppScaffold(timeText = { TimeText() }) {
                val compact = LocalConfiguration.current.screenWidthDp < 215
                val inset = if (compact) 19.dp else 24.dp
                val scroll = rememberLazyListState()
                WearList(
                    state = scroll,
                    contentPadding = PaddingValues(start = inset, end = inset, top = if (compact) 25.dp else 29.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 5.dp),
                    showClockScrim = scroll.canScrollBackward,
                    showScrollIndicator = LocalConfiguration.current.fontScale > 1.1f &&
                        (scroll.canScrollForward || scroll.canScrollBackward),
                ) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.GraphicEq, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("Rewind", fontSize = if (compact) 18.sp else 20.sp,
                                lineHeight = if (compact) 21.sp else 24.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    item {
                        Text(
                            if (state.error) "Couldn't save history. Check storage and try again in Settings → Rewind."
                            else if (compact) "Save history on this watch to see your top songs in 0.5.0?"
                            else "Save listening history on this watch to see your top songs in 0.5.0?",
                            modifier = Modifier.fillMaxWidth().padding(bottom = if (compact) 2.dp else 4.dp),
                            fontSize = if (compact) 12.sp else 13.sp, lineHeight = if (compact) 15.sp else 16.sp,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!state.error) item {
                        Button(
                            onClick = history::acceptInvitation, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(contentColor =
                                if (MaterialTheme.colorScheme.primary.luminance() > .179f) Color.Black else Color.White),
                        ) { RewindAction(if (state.busy) "Saving…" else "Save history") }
                    }
                    item {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = history::dismissInvitation, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(.78f).heightIn(min = 44.dp)) {
                                Text(if (state.error) "Close" else "Not now", fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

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
