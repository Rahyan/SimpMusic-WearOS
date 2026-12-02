package com.maxrave.simpmusic.wear.ui.screens

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.layout.*
import com.maxrave.simpmusic.wear.ui.components.rotaryVolume
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.maxrave.simpmusic.wear.ui.components.ThinProgressBar
import com.maxrave.simpmusic.wear.ui.components.WearScreenHeader
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun VolumeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val volume = remember { (context.applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication).watchVolume }
    var snapshot by remember { androidx.compose.runtime.mutableStateOf(volume.snapshot()) }
    var currentVolume by remember { mutableIntStateOf(snapshot.percent) }
    val maxVolume = 100
    fun syncVolume() { snapshot = volume.snapshot(); currentVolume = snapshot.percent }
    fun changeVolume(direction: Int) { snapshot = volume.adjust(direction); currentVolume = snapshot.percent }
    var chooseStep by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (chooseStep) {
        WatchChoiceScreen(com.maxrave.common.WatchSetting.VOLUME) { chooseStep = false; syncVolume() }
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                syncVolume()
                delay(800L)
            }
        }
    }

    val fraction = currentVolume.toFloat() / maxVolume.toFloat()
    val percent = (fraction * 100f).roundToInt().coerceIn(0, 100)

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 28.dp).rotaryVolume(onVolumeChanged = { current, maximum ->
        currentVolume = current; snapshot = volume.snapshot()
    }),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
        WearScreenHeader("Volume", onBack = onBack)
        Text("$percent%", style = MaterialTheme.typography.titleLarge)
        ThinProgressBar(fraction)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton({ changeVolume(-1) }, Modifier.size(48.dp), enabled = currentVolume > 0) {
                Icon(Icons.Filled.Remove, "Volume down")
            }
            IconButton({ changeVolume(1) }, Modifier.size(48.dp), enabled = currentVolume < maxVolume) {
                Icon(Icons.Filled.Add, "Volume up")
            }
        }
        androidx.wear.compose.material3.TextButton(onClick = { chooseStep = true }) {
            Text(if (snapshot.step == 0) "Step: system" else "Step: ${snapshot.step}%")
        }
        Text("Turn the bezel to adjust", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
