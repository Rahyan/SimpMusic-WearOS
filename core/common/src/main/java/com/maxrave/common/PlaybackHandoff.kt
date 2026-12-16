package com.maxrave.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Queue metadata only. Each device resolves its own media; signed URLs and sessions never travel here. */
data class HandoffTrack(
    val id: String, val title: String, val artist: String = "", val artwork: String = "",
    val durationSeconds: Int = 0, val explicit: Boolean = false,
) {
    fun toJson() = JSONObject().put("id", id).put("title", title).put("artist", artist)
        .put("artwork", artwork).put("durationSeconds", durationSeconds).put("explicit", explicit)

    companion object {
        fun fromJson(json: JSONObject): HandoffTrack {
            val id = json.getString("id")
            require(CatalogItem.validId(CatalogKind.SONG, id)) { "A queue track has an invalid identifier." }
            val title = json.getString("title")
            val artist = json.optString("artist")
            val artwork = json.optString("artwork")
            require(title.isNotBlank() && title.length <= 512 && artist.length <= 512 && artwork.length <= 2048) {
                "A queue track has invalid details."
            }
            require(artwork.isEmpty() || artwork.startsWith("https://")) { "Invalid album artwork." }
            val duration = json.optInt("durationSeconds")
            require(duration in 0..604_800) { "Invalid track duration." }
            return HandoffTrack(id, title, artist, artwork, duration, json.optBoolean("explicit"))
        }
    }
}

data class HandoffFrame(val index: Int, val positionMs: Long, val playWhenReady: Boolean) {
    fun toJson() = JSONObject().put("index", index).put("positionMs", positionMs).put("playWhenReady", playWhenReady)
    companion object {
        fun fromJson(json: JSONObject, count: Int): HandoffFrame {
            val index = json.getInt("index")
            val position = json.getLong("positionMs")
            require(index in 0 until count && position in 0..604_800_000L) { "Invalid playback position." }
            require(json.get("playWhenReady") is Boolean) { "Invalid playback state." }
            return HandoffFrame(index, position, json.getBoolean("playWhenReady"))
        }
    }
}

object PlaybackHandoff {
    const val ACTION = "playback_handoff"
    const val VERSION = 1
    // Resource bounds, never silent truncation. Long queues are transferred in byte-bounded pages.
    const val MAX_TRACKS = 10_000
    const val PAGE_BYTES = 55_000
    const val MAX_BYTES = 4_000_000
    const val PREPARATION_TIMEOUT_MS = PlaybackTimeouts.HANDOFF_PREPARATION_MS
    fun stepTimeoutMs(operation: String): Long = when (operation) {
        "prepare" -> PREPARATION_TIMEOUT_MS + 5_000
        "commit" -> PREPARATION_TIMEOUT_MS + 15_000
        "begin", "capture" -> 30_000
        else -> 15_000
    }
    fun isPendingStep(operation: String, state: String): Boolean = when (operation) {
        "begin" -> state == "receiving" || state == "prepared"
        "chunk" -> state.isEmpty() || state == "receiving"
        "prepare" -> state == "prepared"
        else -> false
    }
    fun request(operation: String, id: String) = JSONObject().put("version", VERSION)
        .put("operation", operation).put("transfer", id)
    fun validateRequest(payload: JSONObject) {
        require(payload.optInt("version") == VERSION) { "Update both apps to transfer playback." }
        require(payload.getString("transfer").matches(Regex("[A-Za-z0-9_-]{16,80}"))) { "Invalid transfer identifier." }
    }
}

fun interface HandoffPeer {
    suspend fun request(payload: JSONObject): JSONObject
}

data class HandoffResult(val playing: Boolean)
class HandoffException(message: String, val sourcePaused: Boolean = false) : Exception(message)

/**
 * Prepare the destination without audio, freeze the source at its latest position, then commit.
 * An uncertain commit never resumes the source until the destination confirms cancellation.
 */
suspend fun movePlayback(
    source: HandoffPeer, destination: HandoffPeer, id: String = UUID.randomUUID().toString(),
): HandoffResult {
    fun message(operation: String) = PlaybackHandoff.request(operation, id)
    var sourcePaused = false
    var destinationBegun = false
    var captured = false
    var frame: HandoffFrame? = null
    suspend fun recoverSource(): Boolean = withContext(NonCancellable) {
        val cancelled = if (!destinationBegun) true else runCatching {
            withTimeout(8_000) { destination.request(message("cancel")).optString("state") == "cancelled" }
        }.getOrDefault(false)
        if (!sourcePaused) return@withContext true
        if (!cancelled) return@withContext false
        runCatching { withTimeout(8_000) { source.request(message("resume")).getBoolean("restored") } }.getOrDefault(false)
    }
    try {
        val header = source.request(message("capture"))
        captured = true
        val count = header.getInt("count")
        require(count in 1..PlaybackHandoff.MAX_TRACKS) { "This queue is too large to transfer. Choose a smaller selection." }
        HandoffFrame.fromJson(header, count)
        destinationBegun = true
        val begun = destination.request(message("begin").put("header", header))
        if (begun.optString("state") == "committed") {
            destinationBegun = false
            check(begun.optString("revision") == header.getString("revision")) { "This transfer already finished. Start a new transfer for the changed queue." }
            return HandoffResult(begun.optBoolean("playing"))
        }
        var offset = 0
        var bytes = 0
        while (offset < count) {
            val page = source.request(message("page").put("offset", offset))
            val rows = page.getJSONArray("tracks")
            require(rows.length() in 1..40 && rows.length() <= count - offset) { "The source sent an incomplete queue." }
            repeat(rows.length()) { HandoffTrack.fromJson(rows.getJSONObject(it)) }
            bytes += rows.toString().toByteArray(Charsets.UTF_8).size
            require(bytes <= PlaybackHandoff.MAX_BYTES) { "This queue has too much metadata to transfer." }
            val next = destination.request(message("chunk").put("offset", offset).put("tracks", rows)).getInt("nextOffset")
            require(next == offset + rows.length()) { "The destination did not confirm the full queue." }
            offset = next
        }
        check(destination.request(message("prepare")).optString("state") == "prepared") { "The destination could not prepare this track." }
        // This request can reach the source even if its acknowledgement is lost.
        sourcePaused = true
        frame = HandoffFrame.fromJson(source.request(message("pause")), count)
        val commit = message("commit").put("frame", frame.toJson())
        val committed = try { destination.request(commit) } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            val status = runCatching { destination.request(message("status")) }.getOrNull()
            when (status?.optString("state")) {
                "committed" -> status
                "prepared" -> destination.request(commit)
                else -> throw error
            }
        }
        check(committed.optString("state") == "committed" && committed.optBoolean("playing") == frame.playWhenReady) {
            "The destination did not confirm playback."
        }
        // Playback ownership is already confirmed. Losing this housekeeping acknowledgement must not roll it back.
        val finished = runCatching { source.request(message("finish")) }.getOrNull()
        check(finished?.optString("state") != "changed") { "The source queue changed during transfer. Try again." }
        return HandoffResult(frame.playWhenReady)
    } catch (error: Exception) {
        val restored = recoverSource()
        if (error is CancellationException && error !is TimeoutCancellationException) throw error
        val detail = if (error is TimeoutCancellationException) "The destination took too long to prepare playback. Try again."
            else error.message?.takeIf { it.isNotBlank() } ?: "Playback could not be transferred."
        throw HandoffException(if (restored) detail else
            "Playback is paused because the transfer could not be confirmed. Check the other device before resuming.", sourcePaused && !restored)
    } finally {
        if (captured) withContext(NonCancellable) {
            runCatching { withTimeout(4_000) { source.request(message("release")) } }
        }
    }
}

fun handoffPage(tracks: List<HandoffTrack>, offset: Int): JSONArray {
    require(offset in tracks.indices) { "Invalid queue page." }
    val rows = JSONArray()
    var bytes = 2
    for (track in tracks.drop(offset).take(40)) {
        val json = track.toJson()
        val length = json.toString().toByteArray(Charsets.UTF_8).size + if (rows.length() == 0) 0 else 1
        if (bytes + length > PlaybackHandoff.PAGE_BYTES) break
        rows.put(json)
        bytes += length
    }
    require(rows.length() > 0) { "A queue track has too much metadata to transfer." }
    return rows
}
