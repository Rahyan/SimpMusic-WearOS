package com.maxrave.kotlinytmusicscraper

/** Exercise the same resolver policy as the companion on an ordinary Android emulator. */
class IsolatedPlaybackTestApplication : android.app.Application(), com.maxrave.common.EmbeddedPlaybackClient,
    com.maxrave.common.GuestAssistPreference {
    var bluetoothHelp = false
    override suspend fun bluetoothHelpEnabled(): Boolean = bluetoothHelp
}
