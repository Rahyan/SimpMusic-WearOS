package com.maxrave.common

import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

enum class MusicToolOperation {
    PREVIEW_PLAYLIST_ADD, PLAYLISTS, PLAYLIST, CREATE_PLAYLIST, SAVE_PLAYLIST, DELETE_PLAYLIST, ADD_TO_PLAYLIST,
    SHORTCUTS, SET_SHORTCUT, MIXES, SAVE_MIX, DELETE_MIX, REFRESH_MIX,
    DOWNLOADS, DOWNLOAD_ACTION, DOWNLOAD_VERSIONS, DOWNLOAD_REPLACE, ACCOUNTS, SELECT_ACCOUNT,
}

// The largest edit is an array of row indices (~49 KB for 10,000 entries).
// Metadata is paged independently. No partial update is ever applied to Room.
const val MAX_EDIT_TRACKS = 10_000
const val PLAYLIST_PAGE_SIZE = 100

fun <T> applyPlaylistOrder(current: List<T>, order: JSONArray): List<T> {
    require(order.length() <= current.size && current.size <= MAX_EDIT_TRACKS)
    val used = BooleanArray(current.size)
    return List(order.length()) { i ->
        val at = order.get(i)
        require(at is Int && at in current.indices && !used[at]) { "This playlist changed. Refresh before editing." }
        used[at] = true
        current[at]
    }
}

data class PlaylistEdit(val id: Long, val title: String, val tracks: List<String>, val revision: String) {
    companion object {
        fun fromJson(json: JSONObject): PlaylistEdit {
            val id = json.getLong("id")
            val title = json.getString("title").trim()
            val array = json.getJSONArray("tracks")
            require(id > 0 && title.length in 1..120 && array.length() <= MAX_EDIT_TRACKS) { "Choose a name and up to $MAX_EDIT_TRACKS tracks." }
            val tracks = (0 until array.length()).map { array.getString(it) }
            require(tracks.all { CatalogItem.validId(CatalogKind.SONG, it) }) { "A track identifier is invalid." }
            val revision = json.optString("revision")
            require(revision.isEmpty() || revision.matches(Regex("[a-f0-9]{64}"))) { "Refresh the playlist before editing it." }
            return PlaylistEdit(id, title, tracks, revision)
        }
    }
}

fun localPlaylistRevision(title: String, tracks: List<String>, linkedId: String?): String =
    bridgeDigest(JSONObject().put("title", title).put("tracks", JSONArray(tracks)).put("linked", linkedId.orEmpty()).toString())

data class VersionCandidate(val id: String, val title: String, val artist: String, val seconds: Int?)

private fun words(text: String): Set<String> = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("\\b(official|music video|audio|lyrics|video|visualizer)\\b"), " ")
    .split(Regex("[^\\p{L}\\p{N}]+" )).filter { it.length > 1 }.toSet()

/** Suggestions only: callers must ask the listener to choose a recording. */
fun matchingVersions(original: VersionCandidate, candidates: List<VersionCandidate>): List<VersionCandidate> {
    val title = words(original.title)
    val artist = words(original.artist)
    val changedRecordings = setOf("mashup", "cover", "nightcore", "slowed", "sped", "8d", "karaoke", "instrumental", "reaction", "tutorial", "remix")
    return candidates.distinctBy { it.id }.filter { candidate ->
        val candidateWords = words(candidate.title)
        val compatibleLength = original.seconds == null || original.seconds <= 0 || candidate.seconds == null ||
            candidate.seconds.toDouble() / original.seconds in .6..1.5
        candidate.id != original.id && CatalogItem.validId(CatalogKind.SONG, candidate.id) &&
            compatibleLength && candidateWords.intersect(changedRecordings).all { it in title } &&
            title.isNotEmpty() && candidateWords.intersect(title).size.toDouble() / title.size >= .6 &&
            (artist.isEmpty() || words(candidate.artist + " " + candidate.title).intersect(artist).isNotEmpty())
    }.sortedByDescending { candidate ->
        val duration = if (original.seconds != null && candidate.seconds != null)
            30.0 / (1 + kotlin.math.abs(original.seconds - candidate.seconds)) else 0.0
        10.0 * words(candidate.title).intersect(title).size / title.size + duration
    }.take(12)
}

data class MixCandidate(val id: String, val title: String, val seconds: Int?, val artistGroup: Int)
data class MixSelection(val ids: List<String>, val seconds: Int, val estimatedBytes: Long, val budgetLimited: Boolean)

data class CompletedMixSelection(val ids: List<String>, val skipped: Int)

/** Failed means the downloader exhausted its retries; queued and unknown files must still wait. */
fun completedMixSelection(pending: List<String>, ready: Set<String>, failed: Set<String>): CompletedMixSelection? {
    if (pending.isEmpty() || pending.any { it !in ready && it !in failed }) return null
    val available = pending.filter { it in ready }
    return CompletedMixSelection(available, pending.size - available.size)
}

/** Keep the previous selection during refresh; a first mix can play its verified files as they arrive. */
fun playableMixIds(current: List<String>, pending: List<String>, ready: Set<String>): List<String> =
    current.filter { it in ready }.ifEmpty { pending.filter { it in ready } }

/** Round-robin artist groups; recent members come last, with a deterministic daily rotation. */
fun selectOfflineMix(candidates: List<MixCandidate>, minutes: Int, budgetMb: Int, rotation: Long, previous: Set<String>,
    quality: DownloadAudioQuality = DownloadAudioQuality.HIGH): MixSelection {
    require(minutes in setOf(30, 60, 90) && budgetMb in setOf(0, 64, 128, 256))
    val random = Random(rotation)
    val groups = candidates.filter { CatalogItem.validId(CatalogKind.SONG, it.id) && it.title.isNotBlank() && (it.seconds ?: 0) in 30..1800 }
        .distinctBy { it.id }.groupBy { it.artistGroup }.values.map { list ->
            list.shuffled(random).sortedBy { it.id in previous }.toMutableList()
        }
    val result = mutableListOf<String>()
    var seconds = 0
    var bytes = 0L
    var limited = false
    val budget = if (budgetMb == 0) Long.MAX_VALUE else budgetMb * 1024L * 1024L
    // Conservative source-size estimates, not a promise of exact bitrate or file size.
    val bytesPerSecond = when (quality) {
        DownloadAudioQuality.LOW -> 8_000L
        DownloadAudioQuality.STANDARD -> 16_000L
        DownloadAudioQuality.HIGH -> 32_000L
    }
    while (groups.any { it.isNotEmpty() } && result.size < 100 && seconds < minutes * 60) {
        for (group in groups) {
            if (result.size >= 100 || seconds >= minutes * 60) break
            if (group.isEmpty()) continue
            val item = group.removeAt(0)
            val duration = checkNotNull(item.seconds)
            val estimate = duration * bytesPerSecond
            if (seconds + duration > minutes * 60) continue
            if (bytes + estimate > budget) { limited = true; continue }
            result += item.id; seconds += duration; bytes += estimate
        }
    }
    return MixSelection(result, seconds, bytes, limited)
}
