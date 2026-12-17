package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.BoundedMemoryCache
import com.maxrave.common.StreamHealthRegistry

internal data class PlayerCandidate(val itag: Int?, val url: String)

internal data class PreflightKey(val url: String, val route: String, val session: Long)
internal const val EMBEDDED_PREFLIGHT_MS = 8_000L

/** Only the full range read by this device counts. Never promote another format,
 * a deferred client, or a URL that failed while the range was in flight. */
internal fun BoundedMemoryCache<PreflightKey, Pair<Long, Boolean>>.rememberVerifiedAudio(
    mediaId: String,
    key: PreflightKey,
    verified: PlayerCandidate,
    candidates: List<PlayerCandidate>,
    now: Long,
): Boolean {
    if (verified.url != key.url || verified !in candidates ||
        StreamHealthRegistry.candidatePenalty(mediaId, verified.itag, verified.url) != 0) return false
    StreamHealthRegistry.rememberCandidate(mediaId, verified.itag, verified.url)
    if (!replaceIf(key, (now + EMBEDDED_PREFLIGHT_MS) to true) { it == null || it.first <= now || it.second }) return false
    return !StreamHealthRegistry.isUrlBlocked(verified.url)
}

/** Client/itag penalties rank alternatives; only an actually rejected URL is ineligible. */
internal fun pickPlayerCandidate(
    mediaId: String,
    candidates: List<PlayerCandidate>,
    maxChecks: Int,
    canProbe: () -> Boolean = { true },
    probe: (PlayerCandidate) -> Boolean,
): PlayerCandidate? {
    val ranked = candidates.distinctBy { it.url }.withIndex().sortedWith(
        compareBy<IndexedValue<PlayerCandidate>> {
            StreamHealthRegistry.candidatePenalty(mediaId, it.value.itag, it.value.url)
        }.thenBy { it.index },
    )
    var checks = 0
    for ((_, candidate) in ranked) {
        StreamHealthRegistry.rememberCandidate(mediaId, candidate.itag, candidate.url)
        if (StreamHealthRegistry.isUrlBlocked(candidate.url)) continue
        if (checks >= maxChecks || !canProbe()) break
        checks++
        if (probe(candidate)) {
            if (!StreamHealthRegistry.isUrlBlocked(candidate.url)) return candidate
            continue
        }
        StreamHealthRegistry.markUrlFailure(candidate.url)
    }
    return null
}
