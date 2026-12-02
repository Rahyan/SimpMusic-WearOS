package com.maxrave.common

/** Source formats only: downloads are never transcoded on the watch. */
enum class DownloadAudioQuality(val wire: String, val label: String) {
    LOW("low", "Low"), STANDARD("standard", "Standard"), HIGH("high", "High");

    fun <T> order(formats: List<T>, itag: (T) -> Int, bitrate: (T) -> Int?, preferOffloadAac: Boolean = false): List<T> {
        val priority = when (this) {
            LOW -> listOf(249, 139, 250, 140, 251)
            STANDARD -> listOf(250, 249, 139, 140, 251)
            HIGH -> if (preferOffloadAac) listOf(140, 251, 250, 249, 139) else listOf(251, 140, 250, 249, 139)
        }
        return formats.sortedWith(compareBy<T> {
            when (this) {
                LOW -> bitrate(it)?.takeIf { value -> value > 0 } ?: estimatedBitrate(itag(it))
                STANDARD -> kotlin.math.abs((bitrate(it)?.takeIf { value -> value > 0 } ?: estimatedBitrate(itag(it))) - 80_000)
                HIGH -> priority.indexOf(itag(it)).takeIf { index -> index >= 0 } ?: priority.size
            }
        }.thenBy { priority.indexOf(itag(it)).takeIf { index -> index >= 0 } ?: priority.size })
    }

    fun next(): DownloadAudioQuality = entries[(ordinal + 1) % entries.size]

    companion object {
        const val KEY = "audio_quality"
        fun fromWire(value: String?): DownloadAudioQuality = entries.firstOrNull { it.wire == value } ?: HIGH
        private fun estimatedBitrate(itag: Int): Int = when (itag) {
            249, 139 -> 48_000
            250 -> 70_000
            251, 140 -> 128_000
            else -> Int.MAX_VALUE
        }
    }
}
