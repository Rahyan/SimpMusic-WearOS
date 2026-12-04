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

private data class PhonePlaybackPreferences(val quality: PhoneStreamingQuality, val normalize: Boolean, val silence: Boolean, val offload: Boolean)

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
    val preferences by remember(data, retry) { combine(data.getString(PhoneStreamingQuality.KEY), data.normalizeVolume, data.skipSilent,
        data.getString(com.maxrave.common.KEY_PHONE_AUDIO_OFFLOAD)) { quality, normalize, silence, offload ->
        PhonePlaybackPreferences(PhoneStreamingQuality.fromWire(quality), normalize == DataStoreManager.TRUE, silence == DataStoreManager.TRUE, offload == DataStoreManager.TRUE)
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
                SettingsChoice(option.label, current.quality == option) { save { data.putString(PhoneStreamingQuality.KEY, option.wire) } }
            }
        }
        Text("Automatic chooses a compatible audio format. Quality changes apply when a stream is resolved; buffered and cached audio is kept. Available formats vary by recording.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
        listOf("Normalize volume" to current.normalize, "Skip silence" to current.silence).forEach { (title, checked) ->
            Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = { enabled -> save {
                if (title == "Normalize volume") data.setNormalizeVolume(enabled) else data.setSkipSilent(enabled)
            } }).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontSize = 15.sp)
                SettingsSwitch(checked)
            }
        }
        Text("Equalizer and decoding", color = Electric, fontSize = 14.sp)
        Action("Open system equalizer", Modifier.fillMaxWidth()) {
            scope.launch {
                try {
                    error = ""
                    val id = com.maxrave.simpmusic.companion.playback.PhonePlaybackRuntime.get(context).audioSessionId()
                    val intent = android.content.Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                        .putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                        .putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
                    if (id > 0) intent.putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, id)
                    context.startActivity(intent)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: android.content.ActivityNotFoundException) { error = "Your phone doesn’t provide a system equalizer. Your headphones’ app may have its own settings." }
                catch (_: Exception) { error = "Couldn’t open the system equalizer." }
            }
        }
        Row(Modifier.fillMaxWidth().toggleable(current.offload, role = Role.Switch, onValueChange = { enabled ->
            save { data.putString(com.maxrave.common.KEY_PHONE_AUDIO_OFFLOAD, if (enabled) DataStoreManager.TRUE else DataStoreManager.FALSE) }
        }).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Hardware audio offload", Modifier.weight(1f), fontSize = 15.sp)
            SettingsSwitch(current.offload)
        }
        Text(if (current.offload && (current.silence || current.normalize))
            "Offload is paused while Normalize volume or Skip silence is enabled."
            else "Standard playback is used by default for equalizer compatibility. Offload can save power on supported phones, but some equalizers may not apply. Changes take effect without restarting the app.",
            color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
        Text("These settings affect phone playback. Watch download quality is set separately in Downloads.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
    }
}
