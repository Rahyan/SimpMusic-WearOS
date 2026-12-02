package com.maxrave.simpmusic.wear.ui.components

import android.media.AudioManager
import android.view.ViewConfiguration
import androidx.compose.foundation.focusable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext

/** Player/volume pages use the bezel for volume; lists retain their ordinary rotary scrolling. */
@Composable fun Modifier.rotaryVolume(enabled: Boolean = true, onVolumeChanged: (Int, Int) -> Unit = { _, _ -> }): Modifier {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onVolumeChanged)
    return rotaryVolumeInput(enabled) { steps ->
        val state = (context.applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication).watchVolume.adjust(steps)
        callback(state.percent, 100)
    }
}

/** Same detent conversion for a remote player; never changes this watch's audio stream. */
@Composable fun Modifier.rotaryVolumeInput(enabled: Boolean = true, onSteps: (Int) -> Unit): Modifier {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val factor = remember(context) { ViewConfiguration.get(context).scaledVerticalScrollFactor }
    val ticks = remember(factor, enabled) { RotaryVolumeSteps(factor) }
    val callback by rememberUpdatedState(onSteps)
    LaunchedEffect(enabled) { if (enabled) focus.requestFocus() }
    if (!enabled) return this
    return onRotaryScrollEvent {
        val steps = ticks.consume(it.verticalScrollPixels, it.uptimeMillis)
        if (steps != 0) {
            callback(steps)
        }
        true
    }.focusRequester(focus).focusable()
}
