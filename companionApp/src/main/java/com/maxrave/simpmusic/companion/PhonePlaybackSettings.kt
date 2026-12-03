package com.maxrave.simpmusic.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.data.playback.PhoneStreamingQuality
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch

@Composable
internal fun PhonePlaybackSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var store by remember { mutableStateOf<DataStoreManager?>(null) }
    var error by remember { mutableStateOf("") }
    var loadError by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        try {
            loadError = ""
            store = com.maxrave.simpmusic.companion.playback.PhonePlaybackRuntime.get(context).playbackPreferences()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { loadError = "Couldn’t open phone playback settings. Try again." }
    }
    if (loadError.isNotBlank()) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(loadError, color = MaterialTheme.colorScheme.error)
            Action("Try again", Modifier.fillMaxWidth()) { retry++ }
        }
        return
    }
    val data = store
    if (data == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val preferences by remember(data, retry) { combine(data.getString(PhoneStreamingQuality.KEY), data.normalizeVolume, data.skipSilent) { quality, normalize, silence ->
        Triple(PhoneStreamingQuality.fromWire(quality), normalize == DataStoreManager.TRUE, silence == DataStoreManager.TRUE)
    }.catch { failure ->
        if (failure is CancellationException) throw failure
        loadError = "Couldn’t read phone playback settings. Try again."
    } }.collectAsStateWithLifecycle(initialValue = null)
    val current = preferences ?: run { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    fun save(block: suspend () -> Unit) { scope.launch {
        try { error = ""; block() } catch (e: Exception) { if (e is CancellationException) throw e; error = "Couldn’t save phone playback settings." }
    } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        Text("Streaming quality", color = Electric, fontSize = 14.sp)
        Column(Modifier.selectableGroup()) {
            PhoneStreamingQuality.entries.forEach { option ->
                SettingsChoice(option.label, current.first == option) { save { data.putString(PhoneStreamingQuality.KEY, option.wire) } }
            }
        }
        Text("Automatic favours compatible hardware audio. Changes apply when a stream is resolved; buffered and cached audio is kept. Available formats vary by recording.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
        listOf("Normalize volume" to current.second, "Skip silence" to current.third).forEach { (title, checked) ->
            Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = { enabled -> save {
                if (title == "Normalize volume") data.setNormalizeVolume(enabled) else data.setSkipSilent(enabled)
            } }).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontSize = 15.sp)
                SettingsSwitch(checked)
            }
        }
        Text("Hardware audio offload is automatic when the phone, audio format and playback settings support it. Watch download quality is set separately in Downloads.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
    }
}
