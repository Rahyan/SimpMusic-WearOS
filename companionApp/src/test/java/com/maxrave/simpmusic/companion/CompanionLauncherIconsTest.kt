package com.maxrave.simpmusic.companion

import com.maxrave.common.AppPalette
import org.junit.Assert.*
import org.junit.Test

class CompanionLauncherIconsTest {
    @Test fun eachAppPaletteAndWallpaperHasADistinctLauncher() {
        val icons = AppPalette.entries.map { CompanionIcon.forPalette(it.wire) } + CompanionIcon.forPalette("wallpaper")
        assertEquals(7, icons.toSet().size)
        assertEquals(CompanionIcon.ORIGINAL, CompanionIcon.forPalette("unsupported"))
    }

    @Test fun olderAndroidSwitchAlwaysLeavesAReachableLauncher() {
        CompanionIcon.entries.forEach { old -> CompanionIcon.entries.forEach { target ->
            val active = mutableSetOf(old)
            launcherIconChanges(target, active).forEach { change ->
                if (change.enabled) active += change.icon else active -= change.icon
                assertTrue("No launcher while changing $old to $target", active.isNotEmpty())
            }
            assertEquals(setOf(target), active)
        } }
    }

    @Test fun disabledOrDuplicateEntriesAreRepairedToTheChosenIcon() {
        listOf(emptySet(), CompanionIcon.entries.toSet()).forEach { starting ->
            val active = starting.toMutableSet()
            launcherIconChanges(CompanionIcon.ORCHID, active).forEach { change ->
                if (change.enabled) active += change.icon else active -= change.icon
            }
            assertEquals(setOf(CompanionIcon.ORCHID), active)
        }
        assertTrue(launcherIconChanges(CompanionIcon.ORCHID, setOf(CompanionIcon.ORCHID)).isEmpty())
    }
}
