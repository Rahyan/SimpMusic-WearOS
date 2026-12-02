package com.maxrave.simpmusic.wear.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.*
import com.maxrave.common.WatchOfflinePack
import com.maxrave.simpmusic.wear.offline.*

@Composable fun OfflineQueueCard(pack: WatchOfflinePack, onPlay: () -> Unit, onRetry: () -> Unit,
    onPause: () -> Unit = {}, onConfigure: (Int?, Int?) -> Unit = { _, _ -> }, onRemove: () -> Unit = {}) {
    if (pack.total == 0) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Offline queue", style = MaterialTheme.typography.titleSmall)
        Text("${pack.ready} / ${pack.total} ready · ${pack.readySeconds / 60} min",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(pack.message, style = MaterialTheme.typography.labelSmall)
        if (pack.sourceTotal > pack.total) Text("First ${pack.total} of ${pack.sourceTotal} songs selected", style = MaterialTheme.typography.labelSmall)
        if (pack.ready < pack.total) Text(OfflineDownloadProgress(active = pack.active, failed = pack.failed,
            waiting = (pack.total - pack.ready - pack.active - pack.failed).coerceAtLeast(0)).statusLabel, style = MaterialTheme.typography.bodySmall)
        FilledTonalButton(onPlay, modifier = Modifier.fillMaxWidth(), enabled = pack.ready > 0) {
            Text(if (pack.ready == pack.total) "Play offline queue" else "Play ready tracks")
        }
        if (pack.ready < pack.total) {
            FilledTonalButton(onRetry, modifier = Modifier.fillMaxWidth()) { Text(if (pack.paused) "Resume downloads" else "Retry downloads") }
            if (!pack.paused) OutlinedButton(onPause, modifier = Modifier.fillMaxWidth()) { Text("Pause downloads") }
        }
        OutlinedButton(onClick = { onConfigure(nextOfflineSongLimit(pack.trackLimit), null) }, modifier = Modifier.fillMaxWidth()) {
            Text("Song limit: ${if (pack.trackLimit == 0) "All songs" else pack.trackLimit}", maxLines = 2)
        }
        OutlinedButton(onClick = { onConfigure(null, nextOfflineSizeLimit(pack.budgetMb)) }, modifier = Modifier.fillMaxWidth()) {
            Text("New-download budget: ${offlineSizeLabel(pack.budgetMb)}", maxLines = 3)
        }
        Text("Existing files stay. Free-space protection always applies.", style = MaterialTheme.typography.labelSmall)
        OutlinedButton(onRemove, modifier = Modifier.fillMaxWidth()) { Text("Stop keeping offline") }
    }
}
