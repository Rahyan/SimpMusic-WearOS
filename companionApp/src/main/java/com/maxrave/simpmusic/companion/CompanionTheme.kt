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
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.maxrave.common.AppPalette
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.maxrave.common.PhonePalette

internal val Ink: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background
internal val Panel: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer
internal val Muted: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Electric: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
internal val Blue: Color @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary

internal const val MATCH_PHONE_COLOURS = "match_phone_colours"
internal fun appearancePreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("companion_appearance", Context.MODE_PRIVATE)

internal const val COMPANION_PALETTE = "palette"
internal fun companionPaletteChoice(saved: String?, legacyMatchPhone: Boolean): String = when {
    saved == "wallpaper" -> "wallpaper"
    AppPalette.entries.any { it.wire == saved } -> saved!!
    legacyMatchPhone -> "wallpaper"
    else -> AppPalette.SIMPMUSIC.wire
}

@Composable
internal fun rememberCompanionPalette(): String {
    val context = LocalContext.current
    val prefs = remember(context) { appearancePreferences(context) }
    fun read() = companionPaletteChoice(prefs.getString(COMPANION_PALETTE, null), prefs.getBoolean(MATCH_PHONE_COLOURS, false))
    var palette by remember(prefs) { mutableStateOf(read()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == COMPANION_PALETTE || key == MATCH_PHONE_COLOURS) palette = read()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return palette
}

@Composable
internal fun rememberMatchPhoneColours() = rememberCompanionPalette() == "wallpaper"

internal fun saveCompanionPalette(context: Context, value: String) {
    require(value == "wallpaper" || AppPalette.entries.any { it.wire == value })
    appearancePreferences(context).edit().putString(COMPANION_PALETTE, value)
        .putBoolean(MATCH_PHONE_COLOURS, value == "wallpaper").apply()
    if (!CompanionLauncherIcons.apply(context, value)) android.widget.Toast.makeText(context,
        "Couldn’t update the launcher icon. Reopen the app to retry.", android.widget.Toast.LENGTH_SHORT).show()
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
    val selected = rememberCompanionPalette()
    val owner = LocalLifecycleOwner.current
    val preview = LocalInspectionMode.current
    LaunchedEffect(context, owner, selected, preview) {
        // Reconcile upgrades/restored preferences after the activity has launched through its current alias.
        if (!preview) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { CompanionLauncherIcons.apply(context, selected) }
    }
    val palette = AppPalette.fromWire(selected)
    val primary = Color(palette.primary)
    val secondary = Color(palette.secondary)
    val tertiary = Color(palette.tertiary)
    val colours = if (selected == "wallpaper" && Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(context)
        else originalColours.copy(primary = primary, secondary = secondary, tertiary = tertiary,
            onPrimary = if (primary.luminance() > .179f) Color.Black else Color.White,
            onSecondary = if (secondary.luminance() > .179f) Color.Black else Color.White,
            onTertiary = if (tertiary.luminance() > .179f) Color.Black else Color.White)
    MaterialTheme(
        colorScheme = colours,
        content = content,
    )
}

@Composable
internal fun SyncCompanionPalette() {
    val context = LocalContext.current
    val colours = MaterialTheme.colorScheme
    val palette = PhonePalette(colours.primary.toArgb(), colours.secondary.toArgb(), colours.tertiary.toArgb())
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(context, owner, palette) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // A persisted Data Item also reaches a temporarily disconnected watch later.
            try {
                val item = PutDataMapRequest.create(PhonePalette.PATH).apply {
                    dataMap.putString("palette", palette.toJson().toString())
                }.asPutDataRequest().setUrgent()
                kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                    Wearable.getDataClient(context).putDataItem(item)
                        .addOnSuccessListener { if (continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
                        .addOnFailureListener { if (continuation.isActive) continuation.resumeWith(Result.failure(it)) }
                }
            } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
        }
    }
}
