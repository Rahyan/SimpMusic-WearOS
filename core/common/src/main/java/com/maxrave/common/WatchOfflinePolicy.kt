package com.maxrave.common

/** Enabled only by the Wear application; the phone application's behaviour is unchanged. */
object WatchOfflinePolicy {
    @Volatile var enabled: Boolean = false
    @Volatile var readyIds: Set<String> = emptySet()

    fun requireOnline() {
        if (enabled) throw java.io.IOException("Offline mode is on. Turn it off to browse or download music.")
    }
}

const val SHUFFLE_DOWNLOADS_ID = "downloads_all"
