package com.maxrave.common

/** UI progress is read locally; the background service need not publish several times a second. */
object WatchPlaybackWork {
    @Volatile var activityVisible = false
    @Volatile var preciseTimingRequired = false
    fun progressIntervalMs(visible: Boolean, interactive: Boolean, precise: Boolean): Long =
        if ((visible && interactive) || precise) 1_000L else 5_000L
}

object WatchPlaybackGain { @Volatile var value = 1f }
