package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.StreamHealthRegistry

internal data class PlayerCandidate(val itag: Int?, val url: String)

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
