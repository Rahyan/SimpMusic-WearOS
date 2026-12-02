package com.maxrave.common

import org.junit.Assert.*
import org.junit.Test

class FineVolumeTest {
    @Test fun customInputRejectsInvalidPercentages() {
        assertEquals(3, customVolumeStep(" 3 "))
        assertEquals(100, customVolumeStep("100"))
        listOf("0", "101", "-2", "2.5", "3%", "+3", "", "999999999999").forEach { assertNull(it, customVolumeStep(it)) }
    }
    @Test fun allCustomStepsRemainBoundedAndDirectional() {
        for (step in 1..100) for (volume in 0..100) {
            assertTrue(nextVolumePercent(volume, 1, step) in volume..100)
            assertTrue(nextVolumePercent(volume, -1, step) in 0..volume)
            assertEquals(100, nextVolumePercent(volume, Int.MAX_VALUE, step))
            assertEquals(0, nextVolumePercent(volume, Int.MIN_VALUE, step))
        }
    }
    @Test fun fivePercentMovesBetweenNativeSteps() { assertEquals(50, nextVolumePercent(47, 1, 5)); assertEquals(45, nextVolumePercent(47, -1, 5)); assertEquals(55, nextVolumePercent(50, 1, 5)) }
    @Test fun splitAndBatchedStepsStayBounded() { assertEquals(100, nextVolumePercent(99, Int.MAX_VALUE, 2)); assertEquals(0, nextVolumePercent(1, Int.MIN_VALUE, 2)); assertEquals(50, nextVolumePercent(40, 2, 5)) }
    @Test fun midpointUsesAttenuationBelowNextNativeStep() { val t = fineVolumeTarget(50, 15, -24f, -20f); assertEquals(8, t.systemIndex); assertTrue(t.gain in .79f.. .80f) }
    @Test fun allTargetsAreMonotonicAndNeverAmplify() {
        var previous = 0f
        for (percent in 0..100) { val t = fineVolumeTarget(percent, 15); val effective = t.systemIndex * t.gain
            assertTrue(t.systemIndex in 0..15); assertTrue(t.gain in 0f..1f); assertTrue(effective + .0001f >= previous); previous = effective }
    }
    @Test fun muteAndExactNativeStepsDoNotNeedAttenuation() { assertEquals(FineVolumeTarget(0, 1f), fineVolumeTarget(0, 15)); assertEquals(FineVolumeTarget(15, 1f), fineVolumeTarget(100, 15)); assertEquals(FineVolumeTarget(3, 1f), fineVolumeTarget(20, 15)) }
    @Test fun infiniteMuteDbUsesFiniteFallback() { assertTrue(fineVolumeTarget(1, 15, Float.NEGATIVE_INFINITY, -55f).gain.isFinite()) }
    @Test fun backgroundTickerSlowsUnlessTimingFeatureNeedsIt() { assertEquals(5000L, WatchPlaybackWork.progressIntervalMs(false, false, false)); assertEquals(1000L, WatchPlaybackWork.progressIntervalMs(true, true, false)); assertEquals(5000L, WatchPlaybackWork.progressIntervalMs(true, false, false)); assertEquals(1000L, WatchPlaybackWork.progressIntervalMs(false, false, true)) }
}
