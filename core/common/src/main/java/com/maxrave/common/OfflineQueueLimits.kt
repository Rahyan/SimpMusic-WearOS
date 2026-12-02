package com.maxrave.common

data class OfflineTrackEstimate(val id: String, val title: String, val durationSeconds: Int?)

/** Estimate unique audio files without imposing a song-count or fixed pack-size ceiling. */
fun validateOfflineQueue(tracks: List<OfflineTrackEstimate>): Long {
    require(tracks.isNotEmpty()) { "Choose a queue with at least one track." }
    require(tracks.all { it.id.isNotBlank() && it.title.isNotBlank() }) { "Queue metadata is incomplete." }
    require(tracks.all { (it.durationSeconds ?: 0) <= 86_400 }) { "A track duration is invalid. Refresh its details." }
    return tracks.distinctBy { it.id }.sumOf(::estimatedOfflineBytes)
}

/** Zero means all songs. Limits select a prefix instead of rejecting the entire collection. */
fun <T> offlineSelection(tracks: List<T>, limit: Int): List<T> {
    require(limit >= 0) { "Choose a valid song limit." }
    return if (limit == 0) tracks else tracks.take(limit)
}
