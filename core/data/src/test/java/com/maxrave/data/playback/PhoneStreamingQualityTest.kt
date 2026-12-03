package com.maxrave.data.playback

import org.junit.Assert.*
import org.junit.Test

class PhoneStreamingQualityTest {
    private data class Audio(val itag: Int, val bitrate: Int)
    private val formats = listOf(Audio(251, 160000), Audio(140, 128000), Audio(139, 48000), Audio(249, 50000))
    @Test fun automaticPrefersCompatibleOffloadButBestRetainsHigherBitrateChoice() {
        assertEquals(140, PhoneStreamingQuality.AUTO.order(formats, { it.itag }, { it.bitrate }, true).first().itag)
        assertEquals(251, PhoneStreamingQuality.HIGH.order(formats, { it.itag }, { it.bitrate }, true).first().itag)
    }
    @Test fun dataSaverPrioritizesSmallRepresentationsAndRetainsFallbacks() {
        val ordered = PhoneStreamingQuality.LOW.order(formats, { it.itag }, { it.bitrate }, true)
        assertTrue(ordered.first().bitrate <= 50000); assertEquals(formats.toSet(), ordered.toSet())
    }
    @Test fun absentOrUnknownPreferencesUseAutomatic() {
        assertEquals(PhoneStreamingQuality.AUTO, PhoneStreamingQuality.fromWire(null))
        assertEquals(PhoneStreamingQuality.AUTO, PhoneStreamingQuality.fromWire("unknown"))
        assertEquals(PhoneStreamingQuality.LOW, PhoneStreamingQuality.fromWire("low"))
    }
}
