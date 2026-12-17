package com.maxrave.kotlinytmusicscraper

/** Exercise the same resolver policy as the companion on an ordinary Android emulator. */
class IsolatedPlaybackTestApplication : android.app.Application(), com.maxrave.common.EmbeddedPlaybackClient,
    com.maxrave.common.GuestAssistPreference {
    var bluetoothHelp = false
    var unavailableDelayMs = 0L
    override suspend fun bluetoothHelpEnabled(): Boolean {
        if (!bluetoothHelp && unavailableDelayMs > 0L) kotlinx.coroutines.delay(unavailableDelayMs)
        return bluetoothHelp
    }
}
