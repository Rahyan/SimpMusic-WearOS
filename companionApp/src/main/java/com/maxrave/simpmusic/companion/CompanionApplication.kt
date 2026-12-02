package com.maxrave.simpmusic.companion

import android.app.Application
import com.maxrave.media3.service.MediaServiceBootstrap
import com.maxrave.simpmusic.companion.playback.PhonePlaybackRuntime

class CompanionApplication : Application(), com.maxrave.common.EmbeddedPlaybackClient, MediaServiceBootstrap {
    override fun onCreate() {
        super.onCreate()
        com.maxrave.logger.Logger.configure(java.io.File(filesDir, "diagnostics"), BuildConfig.DEBUG)
    }
    val phonePlayback by lazy { PhonePlaybackRuntime(this) }
    override fun initializePlayback() = phonePlayback.initializePlayback()
}
