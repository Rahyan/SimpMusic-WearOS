package com.maxrave.simpmusic.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class CompanionPaletteTest {
    @Test fun olderWallpaperPreferenceKeepsItsChoice() {
        assertEquals("wallpaper", companionPaletteChoice(null, true))
        assertEquals("original", companionPaletteChoice(null, false))
    }
    @Test fun explicitPaletteOverridesLegacyWallpaperFlag() {
        assertEquals("orchid", companionPaletteChoice("orchid", true))
        assertEquals("wallpaper", companionPaletteChoice("wallpaper", false))
    }
    @Test fun unsupportedSavedValueUsesExistingPreference() {
        assertEquals("original", companionPaletteChoice("unsupported", false))
        assertEquals("wallpaper", companionPaletteChoice("unsupported", true))
    }
}
