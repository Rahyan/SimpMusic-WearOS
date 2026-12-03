package com.maxrave.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Enabled only by the Wear application; the phone application's behaviour is unchanged. */
object WatchOfflinePolicy {
    private val offline = MutableStateFlow(false)
    val changes = offline.asStateFlow()
    var enabled: Boolean
        get() = offline.value
        set(value) { offline.value = value }
    @Volatile var readyIds: Set<String> = emptySet()

    fun requireOnline() {
        if (enabled) throw java.io.IOException("Offline mode is on. Turn it off to browse or download music.")
    }
}

const val SHUFFLE_DOWNLOADS_ID = "downloads_all"
