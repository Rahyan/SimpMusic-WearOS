package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.BoundedMemoryCache
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import okhttp3.HttpUrl

internal data class PlayerCandidate(val itag: Int?, val url: String)

/** The watch and companion request audio. Accepting a video URL after all
 * audio representations failed would suppress recovery for the entire track. */
internal fun PlayerResponse.StreamingData.probeCandidates(audioOnly: Boolean): List<PlayerCandidate> {
    val adaptive = adaptiveFormats.filter { it.isAudio && !it.url.isNullOrBlank() }
    val regular = formats.orEmpty().filter { it.isAudio && !it.url.isNullOrBlank() }
    val audio = adaptive + regular
    val ordered = buildList {
        for (tag in listOf(251, 250, 249, 140, 139, 141)) {
            audio.firstOrNull { it.itag == tag }?.let { add(it) }
        }
        addAll(adaptive.sortedBy { it.bitrate })
        addAll(regular.sortedBy { it.bitrate })
        if (!audioOnly) {
            addAll((formats.orEmpty() + adaptiveFormats)
                .filter { !it.isAudio && !it.url.isNullOrBlank() }
                .sortedBy { it.bitrate })
        }
    }
    return ordered.map { PlayerCandidate(it.itag, requireNotNull(it.url)) }.distinctBy { it.url }
}

internal data class PreflightKey(val url: String, val route: String, val session: Long)
internal const val EMBEDDED_PREFLIGHT_MS = 8_000L

// Some media hosts serve a preview even when a later read would be refused.
// Keep the existing one-byte budget. Use only attributes of this exact URL,
// so both candidate selection and the repository cache check the same range.
internal fun HttpUrl.audioProbeOffset(embedded: Boolean): Long {
    if (!embedded || !isHttps || !host.endsWith(".googlevideo.com") || encodedPath != "/videoplayback" ||
        queryParameter("mime")?.startsWith("audio/") != true || queryParameter("range") != null ||
        queryParameter("live") != null
    ) return 0L
    val length = queryParameterValues("clen").singleOrNull()?.toLongOrNull() ?: return 0L
    // Lower bitrate representations of the same recording can end before
    // 2 MiB. Probe the start of their last full 64 KiB instead. Keep the
    // original check if two independent blocks would overlap.
    return if (length >= 2 * 65_536L) minOf(2_097_152L, length - 65_536L) else 0L
}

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
