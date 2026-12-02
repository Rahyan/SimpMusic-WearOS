package com.maxrave.common

import org.junit.Assert.*
import org.junit.Test

class DownloadAudioQualityTest {
    private data class Format(val id: Int, val rate: Int?)
    private val formats = listOf(Format(251, 140_000), Format(249, 48_000), Format(250, 70_000), Format(140, 128_000))
    private fun DownloadAudioQuality.ids(values: List<Format> = formats) = order(values, { it.id }, { it.rate }).map { it.id }

    @Test fun lowChoosesSmallestActualAudioBitrate() { assertEquals(listOf(249, 250, 140, 251), DownloadAudioQuality.LOW.ids()) }
    @Test fun standardPrefersMidrangeAndKeepsFallbacks() { assertEquals(250, DownloadAudioQuality.STANDARD.ids().first()); assertEquals(4, DownloadAudioQuality.STANDARD.ids().size) }
    @Test fun highPreservesExistingWatchPreference() { assertEquals(251, DownloadAudioQuality.HIGH.ids().first()) }
    @Test fun highCanPreferComparableOffloadAacAndKeepsEveryFallback() {
        assertEquals(listOf(140, 251, 250, 249), DownloadAudioQuality.HIGH.order(formats, { it.id }, { it.rate }, true).map { it.id })
    }
    @Test fun offloadPreferenceDoesNotOverrideLowOrStandardQuality() {
        listOf(DownloadAudioQuality.LOW, DownloadAudioQuality.STANDARD).forEach { quality ->
            assertEquals(quality.ids(), quality.order(formats, { it.id }, { it.rate }, true).map { it.id })
        }
        assertEquals(251, DownloadAudioQuality.HIGH.order(formats.filter { it.id != 140 }, { it.id }, { it.rate }, true).first().id)
    }
    @Test fun unknownBitrateDoesNotBreakLowOrdering() { assertEquals(listOf(249, 250, 251), DownloadAudioQuality.LOW.ids(listOf(Format(251, null), Format(250, null), Format(249, null)))) }
    @Test fun absentPreferredFormatsStillUseAvailableAudio() { assertEquals(listOf(999), DownloadAudioQuality.LOW.ids(listOf(Format(999, 55_000)))) }
    @Test fun savedPreferenceIsStableAndLegacyDefaultsToHigh() { DownloadAudioQuality.entries.forEach { assertEquals(it, DownloadAudioQuality.fromWire(it.wire)) }; assertEquals(DownloadAudioQuality.HIGH, DownloadAudioQuality.fromWire(null)); assertEquals(DownloadAudioQuality.HIGH, DownloadAudioQuality.fromWire("invalid")) }
}
