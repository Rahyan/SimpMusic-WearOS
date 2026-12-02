package com.maxrave.simpmusic.wear.offline

import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.common.OfflinePlaylistPlan
import kotlinx.coroutines.sync.Mutex

internal object OfflineDispatch {
    val lock = Mutex()
    const val BATCH_SIZE = 20
    const val FREE_RESERVE = 128L * 1024 * 1024
}

internal val activeDownloadStates = setOf(DownloadHandler.STATE_QUEUED, DownloadHandler.STATE_DOWNLOADING,
    DownloadHandler.STATE_STOPPED, DownloadHandler.STATE_RESTARTING, DownloadHandler.STATE_REMOVING)

internal data class OfflineDownloadSpace(val remaining: Map<String, Long>, val reservations: Map<String, Long>)

internal data class OfflineDispatchWindow(val replay: Set<String>, val borrowed: Set<String>, val slots: Int) {
    val newSlots: Int get() = (slots - replay.size).coerceAtLeast(0)
}

/** Requests not yet indexed still occupy the shared batch. Replay our own before adding more. */
internal fun offlineDispatchWindow(inventory: Map<String, DownloadHandler.AudioDownload>, ready: Set<String>,
    owned: Map<String, Long>, other: Map<String, Long>): OfflineDispatchWindow {
    val indexed = inventory.keys + ready
    val replay = owned.keys - indexed
    val borrowed = other.keys - indexed - owned.keys
    val slots = (OfflineDispatch.BATCH_SIZE - inventory.values.count { it.state in activeDownloadStates } - borrowed.size).coerceAtLeast(0)
    return OfflineDispatchWindow(replay, borrowed, slots)
}

/** Include other transfers and requests persisted before Media3 has indexed their commands. */
internal fun offlineDownloadSpace(inventory: Map<String, DownloadHandler.AudioDownload>, ready: Set<String>,
    estimates: Map<String, Long>, unindexed: Map<String, Long>): OfflineDownloadSpace {
    val remaining = inventory.mapValues { (id, file) ->
        val full = maxOf(file.contentLength, estimates[id] ?: 300L * 32_000)
        if (id in ready) 0L else if (file.state == DownloadHandler.STATE_COMPLETED) full
        else (full - file.bytes).coerceAtLeast(0)
    }
    val reservations = inventory.filterValues { it.state in activeDownloadStates }.keys
        .associateWith { remaining.getValue(it) }.toMutableMap()
    unindexed.filterKeys { it !in inventory && it !in ready }.forEach { (id, bytes) ->
        reservations[id] = maxOf(reservations[id] ?: 0, bytes)
    }
    return OfflineDownloadSpace(remaining, reservations)
}

internal fun offlineBudgetBytes(megabytes: Int): Long = if (megabytes == 0) Long.MAX_VALUE else megabytes * 1024L * 1024L

/** An unfinished file may use less than its reservation; revisit a temporary limit after it settles. */
internal fun OfflinePlaylistPlan.waitsForReservations(inventory: Map<String, DownloadHandler.AudioDownload>): Boolean =
    (storageBlocked || budgetBlocked) && (downloadIds.isNotEmpty() || inventory.any { (id, file) ->
        file.state in activeDownloadStates && (storageBlocked || id in ownedEstimates)
    })

internal fun mergeOfflineReservations(first: Map<String, Long>, second: Map<String, Long>): Map<String, Long> =
    (first.keys + second.keys).associateWith { maxOf(first[it] ?: 0, second[it] ?: 0) }

internal val offlineSongLimits = listOf(0, 50, 100, 250, 500, 1000)
internal val offlineSizeLimits = listOf(0, 256, 512, 1024, 2048)

internal data class OfflineDownloadProgress(val ready: Int = 0, val active: Int = 0, val failed: Int = 0, val waiting: Int = 0)

internal val OfflineDownloadProgress.statusLabel: String get() = buildList {
    if (active > 0) add("$active downloading")
    if (waiting > 0) add("$waiting waiting")
    if (failed > 0) add("$failed failed")
}.joinToString(" · ")

internal fun offlineDownloadProgress(ids: List<String>, ready: Set<String>, inventory: Map<String, DownloadHandler.AudioDownload>): OfflineDownloadProgress {
    var complete = 0; var active = 0; var failed = 0; var waiting = 0
    for (id in ids) when {
        id in ready -> complete++
        inventory[id]?.state == DownloadHandler.STATE_DOWNLOADING -> active++
        inventory[id]?.state == DownloadHandler.STATE_FAILED -> failed++
        else -> waiting++
    }
    return OfflineDownloadProgress(complete, active, failed, waiting)
}

internal fun nextOfflineSongLimit(value: Int): Int = offlineSongLimits[(offlineSongLimits.indexOf(value) + 1) % offlineSongLimits.size]
internal fun nextOfflineSizeLimit(value: Int): Int = offlineSizeLimits[(offlineSizeLimits.indexOf(value) + 1) % offlineSizeLimits.size]
internal fun offlineSizeLabel(value: Int): String = when {
    value == 0 -> "No limit"
    value >= 1024 -> "${value / 1024} GB"
    else -> "$value MB"
}
