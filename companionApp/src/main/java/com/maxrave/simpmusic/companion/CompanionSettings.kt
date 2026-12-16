package com.maxrave.simpmusic.companion

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.window.DialogProperties
import com.maxrave.common.WatchSetting
import com.maxrave.common.AppPalette
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/** A normal full-page settings surface, shared by account and update routes. */
@Composable
internal fun CompanionSettingsPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = Ink, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", Modifier.size(22.dp))
                    }
                    Text(title, Modifier.padding(start = 10.dp), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
            }
        }
    }
}

@Composable
internal fun SettingsLink(title: String, subtitle: String, onClick: () -> Unit, enabled: Boolean = true) {
    Surface(onClick = onClick, enabled = enabled, color = Ink) {
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = Muted, modifier = Modifier.size(20.dp))
        }
    }
}

/** The whole row is a radio target; the small indicator has no separate padded surface. */
@Composable
internal fun SettingsChoice(label: String, selected: Boolean, enabled: Boolean = true, colours: List<Color> = emptyList(), onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 56.dp).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp).border(2.dp, if (selected) Electric else Muted, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(10.dp).background(Electric, CircleShape))
        }
        Text(label, modifier = Modifier.weight(1f), fontSize = 15.sp, color = if (enabled) MaterialTheme.colorScheme.onSurface else Muted)
        if (colours.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            colours.forEach { colour -> Box(Modifier.size(12.dp).background(colour, CircleShape)) }
        }
    }
}

@Composable
internal fun CompanionAppearanceScreen() {
    val context = LocalContext.current
    val selected = rememberCompanionPalette()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text("Companion colours", fontSize = 14.sp, color = Muted)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.selectableGroup()) {
            AppPalette.entries.forEach { palette ->
                SettingsChoice(palette.label, selected == palette.wire,
                    colours = listOf(Color(palette.primary), Color(palette.secondary), Color(palette.tertiary))) {
                    saveCompanionPalette(context, palette.wire)
                }
            }
            SettingsChoice("Phone wallpaper", selected == "wallpaper", Build.VERSION.SDK_INT >= 31) {
                saveCompanionPalette(context, "wallpaper")
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(if (Build.VERSION.SDK_INT >= 31) "Phone wallpaper uses your Android colour palette. To use it on the watch too, choose Follow phone in Watch settings."
            else "Wallpaper colours need Android 12 or newer. Your watch can still follow the companion’s SimpMusic colours.",
            color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@Composable
internal fun CompanionWatchSettings(node: String, choice: WatchSetting?, onChoice: (WatchSetting?) -> Unit, request: suspend (JSONObject) -> JSONObject) {
    val scope = rememberCoroutineScope()
    val editor = remember(node) { WatchSettingsEditor(scope, node, request) }
    val edit by editor.state.collectAsStateWithLifecycle()
    DisposableEffect(editor) { onDispose { editor.close() } }
    LaunchedEffect(editor) { editor.refresh() }
    var customVolume by remember(node, choice) { mutableStateOf(false) }
    fun save(setting: WatchSetting, value: String) {
        val result = editor.save(setting, value)
        scope.launch { if (result.await()) { customVolume = false; onChoice(null) } }
    }
    BackHandler(choice != null) { onChoice(null) }
    if (customVolume && choice == WatchSetting.VOLUME) CustomVolumeDialog(
        current = edit.value(WatchSetting.VOLUME), busy = edit.loading || WatchSetting.VOLUME.key in edit.pending, error = edit.error,
        onDismiss = { customVolume = false }, onSave = { save(WatchSetting.VOLUME, it.toString()) })
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
        if (edit.error.isNotEmpty()) {
            Text(edit.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
            TextButton(enabled = !edit.loading && edit.pending.isEmpty() && node.isNotBlank(), onClick = { editor.refresh() }) { Text("Refresh from watch") }
        }
        if (edit.confirmed.isEmpty()) {
            if (edit.error.isEmpty()) {
                Text("Loading watch settings…", color = Muted, fontSize = 14.sp)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
            }
            return@Column
        }
        val selected = choice
        if (selected != null) {
            Text(selected.description, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
            Column(Modifier.selectableGroup()) {
                selected.choices.forEach { option -> SettingsChoice(option.label, edit.value(selected) == option.value,
                    !edit.loading && selected.key !in edit.pending) { save(selected, option.value) } }
                if (selected == WatchSetting.VOLUME) {
                    val current = edit.value(selected)
                    val custom = selected.choices.none { it.value == current }
                    SettingsChoice(if (custom) "Custom: $current%" else "Custom…", custom,
                        !edit.loading && selected.key !in edit.pending) { customVolume = true }
                }
            }
            if (selected.key in edit.pending) LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text("Changes are saved on your watch. Its controls use the same settings.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.padding(bottom = 16.dp))
            TextButton(enabled = !edit.loading && edit.pending.isEmpty() && node.isNotBlank(), onClick = { editor.refresh() }, contentPadding = PaddingValues(0.dp)) {
                Text("Refresh from watch")
            }
            WatchSetting.entries.filter { it.key in edit.confirmed }.groupBy { it.group }.forEach { (group, settings) ->
                Text(group, color = Electric, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
                settings.forEach { setting ->
                    val value = edit.value(setting)
                    val pending = setting.key in edit.pending
                    val available = !edit.loading && node.isNotBlank()
                    if (setting.isToggle) Row(Modifier.fillMaxWidth().toggleable(
                        value = value == "TRUE", role = Role.Switch, enabled = available && !pending,
                        onValueChange = { editor.save(setting, if (it) "TRUE" else "FALSE") }).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(setting.title, fontSize = 15.sp)
                            Text(setting.description, fontSize = 12.sp, color = Muted, lineHeight = 17.sp)
                        }
                        Box(contentAlignment = Alignment.Center) {
                            SettingsSwitch(checked = value == "TRUE", enabled = available)
                            if (pending) CircularProgressIndicator(Modifier.size(10.dp).align(Alignment.TopEnd), strokeWidth = 1.5.dp)
                        }
                    } else SettingsLink(setting.title, setting.label(value), enabled = available && !pending, onClick = { onChoice(setting) })
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .4f))
                }
            }
        }
        if (edit.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun CustomVolumeDialog(current: String, busy: Boolean, error: String, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var input by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(current.takeUnless { it == "0" } ?: "5") }
    val focus = remember { FocusRequester() }
    val step = com.maxrave.common.customVolumeStep(input)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnBackPress = !busy, dismissOnClickOutside = !busy)) {
        Surface(shape = RoundedCornerShape(16.dp), color = Panel,
            modifier = Modifier.padding(24.dp).widthIn(max = 400.dp).fillMaxWidth()) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Custom volume step", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("A whole percentage from 1 to 100. Applies to the watch’s bezel and volume buttons.", color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
                OutlinedTextField(input, onValueChange = { input = it.take(8) }, enabled = !busy, singleLine = true,
                    label = { Text("Step size") }, suffix = { Text("%") }, shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (step != null && !busy) onSave(step) }),
                    isError = input.isNotBlank() && step == null)
                if (input.isNotBlank() && step == null) Text("Enter a whole number from 1 to 100.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("Cancel", Modifier.weight(1f), enabled = !busy, onClick = onDismiss)
                    Action(if (busy) "Saving…" else "Save", Modifier.weight(1f), primary = true, enabled = step != null && !busy) { onSave(checkNotNull(step)) }
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

/** The row owns input/semantics; Off must remain visibly available. */
@Composable
internal fun SettingsSwitch(checked: Boolean, enabled: Boolean = true) {
    Switch(checked = checked, onCheckedChange = null, enabled = enabled,
        colors = SwitchDefaults.colors(
            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f)))
}
