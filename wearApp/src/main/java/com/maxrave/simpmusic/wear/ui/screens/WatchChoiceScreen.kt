package com.maxrave.simpmusic.wear.ui.screens

import androidx.activity.compose.BackHandler
import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.wear.input.RemoteInputIntentHelper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.*
import com.maxrave.common.WatchSetting
import com.maxrave.common.customVolumeStep
import com.maxrave.simpmusic.wear.WatchSettingsStore
import com.maxrave.simpmusic.wear.ui.components.WearList
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import kotlinx.coroutines.launch

@Composable
internal fun WatchChoiceScreen(setting: WatchSetting, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { WatchSettingsStore(context) }
    val scope = rememberCoroutineScope()
    var value by remember(setting) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun save(next: String) { scope.launch {
        busy = true; error = ""
        try { store.write(setting, next); value = store.read(setting) }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = "Couldn’t save. Try again." }
        finally { busy = false }
    } }
    val customInput = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val entered = result.data?.let(RemoteInput::getResultsFromIntent)?.getCharSequence("volume_step")?.toString().orEmpty()
            val step = customVolumeStep(entered)
            if (step != null) save(step.toString()) else {
                error = "Enter a whole number from 1 to 100."
                android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(setting) { value = store.read(setting) }
    BackHandler(onBack = onBack)
    WearList(modifier = Modifier.selectableGroup()) {
        item { WearScreenHeader(setting.title, onBack = onBack) }
        if (error.isNotEmpty()) item { Text(error, style = MaterialTheme.typography.bodySmall) }
        items(setting.choices.size) { index ->
            val choice = setting.choices[index]
            FilledTonalButton(enabled = value != null && !busy,
                modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton; selected = value == choice.value },
                onClick = { save(choice.value) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (setting == WatchSetting.COLOURS) {
                        val palette = com.maxrave.common.AppPalette.entries.firstOrNull { it.wire == choice.value }
                        if (palette != null) Box(Modifier.size(18.dp).background(Color(palette.primary), CircleShape))
                        else Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(18.dp))
                    }
                    Text(choice.label, Modifier.weight(1f))
                    if (value == choice.value) Icon(Icons.Rounded.Check, "Selected", Modifier.size(20.dp))
                }
            }
        }
        if (setting == WatchSetting.VOLUME) item {
            val custom = value != null && setting.choices.none { it.value == value }
            FilledTonalButton(enabled = value != null && !busy, modifier = Modifier.fillMaxWidth()
                .semantics { role = Role.RadioButton; selected = custom }, onClick = {
                val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
                RemoteInputIntentHelper.putRemoteInputsExtra(intent,
                    listOf(RemoteInput.Builder("volume_step").setLabel("Step size (1–100%)").build()))
                customInput.launch(intent)
            }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (custom) "Custom: $value%" else "Custom…", Modifier.weight(1f))
                    if (custom) Icon(Icons.Rounded.Check, "Selected", Modifier.size(20.dp))
                }
            }
        }
        if (setting == WatchSetting.COLOURS) item {
            Text("Follow phone uses the companion’s colours. Open the companion once to sync; the last palette stays available when disconnected.",
                style = MaterialTheme.typography.bodySmall)
        }
        else item { Text(setting.description, style = MaterialTheme.typography.bodySmall) }
    }
}
