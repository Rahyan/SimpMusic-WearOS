package com.maxrave.simpmusic.wear.net

import org.junit.Assert.*
import org.junit.Test

class ValidatedNetworkBindingTest {
    @Test fun failedBindIsRetriedInsteadOfRememberedAsSuccessful() {
        val calls = mutableListOf<String?>()
        var succeeds = false
        val state = ValidatedNetworkBinding<String>({ "wifi" }, { calls += it; succeeds })
        state.start()
        succeeds = true
        state.refresh()
        state.refresh()
        assertEquals(listOf("wifi", "wifi"), calls)
    }

    @Test fun callbacksAfterStopCannotRebindTheProcess() {
        val calls = mutableListOf<String?>()
        val state = ValidatedNetworkBinding<String>({ "wifi" }, { calls += it; true })
        state.start(); state.stop(); state.refresh(); state.refresh("wifi")
        assertEquals(listOf("wifi", null), calls)
    }

    @Test fun aLostNetworkIsExcludedEvenIfThePlatformSnapshotIsStale() {
        val calls = mutableListOf<String?>()
        val state = ValidatedNetworkBinding<String>({ lost -> listOf("wifi-a", "wifi-b").firstOrNull { it !in lost } }, { calls += it; true })
        state.start(); state.refresh("wifi-a"); state.refresh()
        assertEquals(listOf("wifi-a", "wifi-b"), calls)
        state.available("wifi-a")
        assertEquals(listOf("wifi-a", "wifi-b", "wifi-a"), calls)
    }

    @Test fun failedReleaseCanBeRetriedWithoutAcceptingLateCallbacks() {
        var succeeds = true
        val calls = mutableListOf<String?>()
        val state = ValidatedNetworkBinding<String>({ "wifi" }, { calls += it; succeeds })
        state.start(); succeeds = false; state.stop(); state.refresh()
        succeeds = true; state.stop()
        assertEquals(listOf("wifi", null, null), calls)
    }
}
