package com.maxrave.data.playback

import com.maxrave.common.DownloadAudioQuality

/** Phone streaming preference; watch download encodings keep their own pinned policy. */
enum class PhoneStreamingQuality(val wire: String, val label: String) {
    AUTO("auto", "Automatic"), LOW("low", "Data saver"), HIGH("high", "Best available");

    fun <T> order(formats: List<T>, itag: (T) -> Int, bitrate: (T) -> Int?, offloadAac: Boolean): List<T> = when (this) {
        AUTO -> DownloadAudioQuality.HIGH.order(formats, itag, bitrate, offloadAac)
        LOW -> DownloadAudioQuality.LOW.order(formats, itag, bitrate)
        HIGH -> formats.sortedByDescending { bitrate(it) ?: 0 }
    }

    companion object {
        const val KEY = "companion_stream_quality"
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: AUTO
    }
}
