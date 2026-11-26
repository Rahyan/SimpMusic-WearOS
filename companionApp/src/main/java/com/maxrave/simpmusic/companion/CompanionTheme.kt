package com.maxrave.simpmusic.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import android.content.Context
import android.content.SharedPreferences
import android.os.Build

internal val Ink: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background
internal val Panel: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer
internal val Muted: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Electric: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
internal val Blue: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary

internal const val MATCH_PHONE_COLOURS = "match_phone_colours"
internal fun appearancePreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("companion_appearance", Context.MODE_PRIVATE)

@Composable
internal fun rememberMatchPhoneColours(): Boolean {
    val context = LocalContext.current
    val prefs = remember(context) { appearancePreferences(context) }
    var enabled by remember(prefs) { mutableStateOf(prefs.getBoolean(MATCH_PHONE_COLOURS, false)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == MATCH_PHONE_COLOURS) enabled = prefs.getBoolean(key, false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

private val originalColours = darkColorScheme(
    primary = Color(0xFFCCF36B), onPrimary = Color(0xFF0B1015),
    background = Color(0xFF0B1015), onBackground = Color(0xFFF4F6F8),
    surface = Color(0xFF151D25), onSurface = Color(0xFFF4F6F8),
    surfaceContainer = Color(0xFF151D25), surfaceContainerHigh = Color(0xFF26333E), surfaceVariant = Color(0xFF24313E),
    onSurfaceVariant = Color(0xFF91A0AF), outline = Color(0xFF2B3742),
    secondary = Color(0xFF8DBBFF), error = Color(0xFFFFB4A9),
)

@Composable
internal fun CompanionTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val matchPhone = rememberMatchPhoneColours()
    MaterialTheme(
        colorScheme = if (matchPhone && Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(context) else originalColours,
        content = content,
    )
}
