package com.maxrave.common

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WatchSettingsTest {
    @Test fun wireChoicesAreUniqueAndDefaultsValid() {
        assertEquals(WatchSetting.entries.size, WatchSetting.entries.map { it.key }.toSet().size)
        WatchSetting.entries.forEach { setting ->
            setting.validate(setting.default)
            assertEquals(setting.choices.size, setting.choices.map { it.value }.toSet().size)
        }
        assertEquals(WatchSetting.COLOURS, WatchSetting.fromKey("wear_accent_preset"))
        assertFalse(WatchSetting.COLOURS.isToggle)
        assertTrue(WatchSetting.WATCH_TIME.isToggle)
    }
    @Test fun arbitraryKeysAndValuesAreRejected() {
        listOf("cookie", "pageId", "automatic", "").forEach { key ->
            assertTrue(runCatching { WatchSetting.fromKey(key) }.isFailure)
        }
        listOf("999", "", "-5", "5.5").forEach { value ->
            assertTrue(runCatching { WatchSetting.VOLUME.validate(value) }.isFailure)
        }
        assertTrue(runCatching { WatchSetting.COLOURS.validate("#ffffff") }.isFailure)
    }
    @Test fun paletteRoundTripsWithoutAlphaOrOverflow() {
        val palette = PhonePalette(0xffccf36b.toInt(), 0xff8dbbff.toInt(), 0xffd0bcff.toInt())
        assertEquals(palette, PhonePalette.fromJson(palette.toJson()))
        assertTrue(runCatching { PhonePalette.fromJson(palette.toJson().put("primary", 0x33ffffff)) }.isFailure)
        assertTrue(runCatching { PhonePalette.fromJson(palette.toJson().put("primary", 4_294_967_295L)) }.isFailure)
        assertTrue(runCatching { PhonePalette.fromJson(JSONObject()) }.isFailure)
    }
    @Test fun customVolumeStepsAreCanonicalAndKeepTheirLabel() {
        for (step in 1..100) WatchSetting.VOLUME.validate(step.toString())
        WatchSetting.VOLUME.validate("0")
        assertEquals("3% (custom)", WatchSetting.VOLUME.label("3"))
        assertEquals("5%", WatchSetting.VOLUME.label("5"))
        assertEquals("System steps", WatchSetting.VOLUME.label("0"))
        listOf("101", "-1", "03", "+3", " 3 ", "3.0", "custom", "2147483648").forEach {
            assertTrue(it, runCatching { WatchSetting.VOLUME.validate(it) }.isFailure)
        }
    }
}
