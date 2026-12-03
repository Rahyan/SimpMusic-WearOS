package com.maxrave.common

/** Download bytes are counted once in the physical cache, regardless of collection membership. */
data class WatchStorageUsage(
    val totalBytes: Long,
    val freeBytes: Long,
    val downloadBytes: Long,
    val savedMusicBytes: Long?,
) {
    val otherDownloadBytes: Long? get() = savedMusicBytes?.let { downloadBytes - it }
    val otherBytes: Long get() = totalBytes - freeBytes - downloadBytes

    companion object {
        fun from(total: Long, free: Long, downloads: Long, savedMusic: Long?): WatchStorageUsage {
            val capacity = total.coerceAtLeast(0)
            val available = free.coerceIn(0, capacity)
            val media = downloads.coerceIn(0, capacity - available)
            return WatchStorageUsage(capacity, available, media, savedMusic?.coerceIn(0, media))
        }
    }
}
