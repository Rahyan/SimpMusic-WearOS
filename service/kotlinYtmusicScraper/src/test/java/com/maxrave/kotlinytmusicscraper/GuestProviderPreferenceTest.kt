package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestProviderPreference
import org.junit.Assert.*
import org.junit.Test

class GuestProviderPreferenceTest {
    private var time = 1_000L
    private val preference = GuestProviderPreference<String> { time }

    @Test fun onlySuccessfulRecoveryWithAStillVerifiedWarmContextChangesTheOrder() {
        assertFalse(preference.preferWeb("bt:en-US", warm = true))
        preference.recoveredThroughWeb("bt:en-US")
        assertTrue(preference.preferWeb("bt:en-US", warm = true))
        assertFalse(preference.preferWeb("bt:en-US", warm = false))
        assertFalse(preference.preferWeb("wifi:en-US", warm = true))
        assertFalse(preference.preferWeb("bt:fr-CA", warm = true))
    }

    @Test fun nativeIsRetriedAfterTheBoundedPreferenceExpires() {
        preference.recoveredThroughWeb("route")
        time += 5 * 60_000 - 1
        assertTrue(preference.preferWeb("route", warm = true))
        time++
        assertFalse(preference.preferWeb("route", warm = true))
    }

    @Test fun failedWebOrSuccessfulNativeRecoveryClearsThePreference() {
        preference.recoveredThroughWeb("route")
        preference.forget("route")
        assertFalse(preference.preferWeb("route", warm = true))
    }

    @Test fun networkChurnCannotGrowThePreferenceCacheIndefinitely() {
        repeat(5) { preference.recoveredThroughWeb("route$it") }
        assertFalse(preference.preferWeb("route0", warm = true))
        assertTrue(preference.preferWeb("route4", warm = true))
    }
}
