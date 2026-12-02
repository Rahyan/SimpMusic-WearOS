package com.maxrave.simpmusic.wear.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.maxrave.common.PhonePalette
import org.json.JSONObject
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Shapes
import androidx.wear.compose.material3.Typography
import androidx.wear.compose.material3.dynamicColorScheme
import com.maxrave.domain.manager.DataStoreManager
import org.koin.core.context.GlobalContext

@Composable
fun WearTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dataStoreManager: DataStoreManager = remember { GlobalContext.get().get() }
    val accentPreset by
        dataStoreManager
            .getString(KEY_WEAR_ACCENT_PRESET)
            .collectAsState(initial = ACCENT_PRESET_DEFAULT)
    val accentMigrated by
        dataStoreManager
            .getString(KEY_WEAR_ACCENT_MIGRATED)
            .collectAsState(initial = null)
    val phonePaletteJson by dataStoreManager.getString(PhonePalette.KEY).collectAsState(initial = null)
    val phonePalette = remember(phonePaletteJson) {
        runCatching { PhonePalette.fromJson(JSONObject(phonePaletteJson.orEmpty())) }.getOrNull()
    }
    val supportedPresetValues =
        remember {
            setOf(
                ACCENT_PRESET_OCEAN,
                ACCENT_PRESET_FOREST,
                ACCENT_PRESET_SUNSET,
                ACCENT_PRESET_MONO,
                ACCENT_PRESET_PHONE,
                ACCENT_PRESET_ORCHID,
            )
        }
    val normalizedPreset =
        when {
            accentPreset.isNullOrBlank() -> ACCENT_PRESET_DEFAULT
            accentPreset in supportedPresetValues -> accentPreset!!
            else -> ACCENT_PRESET_DEFAULT
        }
    LaunchedEffect(accentPreset, accentMigrated) {
        if (accentPreset != normalizedPreset) {
            dataStoreManager.putString(KEY_WEAR_ACCENT_PRESET, normalizedPreset)
        }
        if (accentMigrated == WEAR_ACCENT_MIGRATION_DONE) return@LaunchedEffect
        dataStoreManager.putString(KEY_WEAR_ACCENT_MIGRATED, WEAR_ACCENT_MIGRATION_DONE)
    }
    val baseScheme = dynamicColorScheme(context) ?: ColorScheme()
    val scheme = remember(baseScheme, normalizedPreset, phonePalette) {
        val accents = if (normalizedPreset == ACCENT_PRESET_PHONE && phonePalette != null) baseScheme.copy(
            primary = Color(phonePalette.primary), primaryDim = Color(phonePalette.primary),
            secondary = Color(phonePalette.secondary), secondaryDim = Color(phonePalette.secondary),
            tertiary = Color(phonePalette.tertiary), tertiaryDim = Color(phonePalette.tertiary),
        ) else baseScheme.withAccentPreset(if (normalizedPreset == ACCENT_PRESET_PHONE) ACCENT_PRESET_DEFAULT else normalizedPreset)
        accents.copy(
        onPrimary = if (accents.primary.luminance() > .179f) Color.Black else Color.White,
        onSecondary = if (accents.secondary.luminance() > .179f) Color.Black else Color.White,
        onTertiary = if (accents.tertiary.luminance() > .179f) Color.Black else Color.White,
        background = Color.Black, surfaceContainer = Color(0xFF14191E),
        surfaceContainerLow = Color(0xFF0D1115), surfaceContainerHigh = Color(0xFF222A31),
        primaryContainer = Color(0xFF1A252F), onPrimaryContainer = Color(0xFFE8EEF3),
        onSurface = Color(0xFFF0F3F6), onSurfaceVariant = Color(0xFFADB7C1),
    ) }
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
        shapes = Shapes(),
        content = content,
    )
}
