package com.maxrave.common

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class WatchOfflinePolicyTest {
    @After fun restore() { WatchOfflinePolicy.enabled = false; WatchOfflinePolicy.readyIds = emptySet() }
    @Test fun offlineModeRejectsNetworkWork() {
        WatchOfflinePolicy.enabled = true
        try { WatchOfflinePolicy.requireOnline(); fail("Expected offline access to fail") }
        catch (e: java.io.IOException) { assertTrue(e.message!!.contains("Offline mode")) }
    }
    @Test fun ordinaryPhoneAndWatchProcessesStartWithoutTheRestriction() {
        WatchOfflinePolicy.enabled = false
        WatchOfflinePolicy.requireOnline()
    }
}
