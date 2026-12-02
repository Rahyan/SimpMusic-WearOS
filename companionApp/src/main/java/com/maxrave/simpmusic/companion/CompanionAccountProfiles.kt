package com.maxrave.simpmusic.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun CompanionAccountProfiles(node: String, request: suspend (JSONObject) -> JSONObject, phone: Boolean = false, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var data by remember(node) { mutableStateOf(JSONObject()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(node, reload) {
        if (node.isBlank()) { error = "Connect your watch to choose a profile."; return@LaunchedEffect }
        busy = true
        try { data = request(JSONObject().put("operation", "ACCOUNTS")); error = "" }
        catch (e: Exception) { if (e is CancellationException) throw e; error = "Couldn’t load profiles. Try again." }
        finally { busy = false }
    }
    CompanionSettingsPage(if (phone) "Phone YouTube profile" else "Watch YouTube profile", onClose) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("One Google login can have personal and branded profiles. Choose the profile with your music library.")
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error)
            val profiles = data.optJSONArray("profiles")
            if (!busy && data.optBoolean("lookupFailed")) Text("Your profiles couldn’t be loaded. Guest playback is still available; try Reload profiles.")
            if (!busy && profiles?.length() == 0) Text(if (phone) "No profiles saved on this phone. Sign-in is optional; guest playback works without it."
                else "No profiles saved on the watch. Sign in and sync your session first.")
            repeat(profiles?.length() ?: 0) { index -> val profile = profiles!!.getJSONObject(index)
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { scope.launch {
                    busy = true; error = ""
                    try { data = request(JSONObject().put("operation", "SELECT_ACCOUNT").put("id", profile.getString("id")).put("revision", data.getString("revision"))) }
                    catch (e: Exception) { if (e is CancellationException) throw e; error = "Couldn’t select this profile. Reload and try again." }
                    finally { busy = false }
                } }) { Column(Modifier.fillMaxWidth()) {
                    Text((if (profile.optBoolean("selected")) "✓ " else "") + profile.optString("name"))
                    Text(profile.optString("identifier"), style = MaterialTheme.typography.bodySmall)
                } }
            }
        }
        Action("Reload profiles", Modifier.fillMaxWidth(), enabled = !busy) { reload++ }
    }
}
