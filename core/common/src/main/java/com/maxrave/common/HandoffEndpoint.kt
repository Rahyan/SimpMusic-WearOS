package com.maxrave.common

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

data class HandoffQueue(
    val tracks: List<HandoffTrack>, val frame: HandoffFrame, val shuffle: Boolean = false,
    val repeat: Int = 0, val playlistId: String = "", val playlistName: String = "",
) {
    val revision: String by lazy { bridgeDigest(tracks.joinToString("\n") { it.toJson().toString() }) }
    fun header() = frame.toJson().put("count", tracks.size).put("revision", revision)
        .put("shuffle", shuffle).put("repeat", repeat).put("playlistId", playlistId.take(200))
        .put("playlistName", playlistName.take(512))
}

interface HandoffPlaybackEngine {
    suspend fun capture(): HandoffQueue
    suspend fun revision(): String = capture().revision
    /** Must prepare paused, including when the previous player was already prepared. */
    suspend fun prepare(queue: HandoffQueue)
    suspend fun pause(): HandoffFrame
    /** Returns only after actual READY/playing confirmation, or throws. */
    suspend fun activate(frame: HandoffFrame)
    /** Stop a staged/committed transfer only while it still owns the current queue. */
    suspend fun abandon()
}

/** One endpoint serves either role. Owner/node scoping prevents another paired device taking over a ticket. */
class HandoffEndpoint(private val engine: HandoffPlaybackEngine, private val now: () -> Long) {
    private data class Source(val queue: HandoffQueue, var expires: Long,
        var paused: HandoffFrame? = null, var resumed: Boolean = false)
    private data class Target(val header: JSONObject, var expires: Long, val tracks: MutableList<HandoffTrack> = mutableListOf(),
        var state: String = "receiving", var revision: String = "", var bytes: Int = 0)
    private val mutex = Mutex()
    private val sources = linkedMapOf<String, Source>()
    private val targets = linkedMapOf<String, Target>()

    suspend fun execute(owner: String, payload: JSONObject): JSONObject = mutex.withLock {
        PlaybackHandoff.validateRequest(payload)
        val key = owner + ":" + payload.getString("transfer")
        val operation = payload.getString("operation")
        fun state(value: String) = JSONObject().put("state", value)
        suspend fun current() = engine.capture()
        suspend fun source(): Source {
            val source = sources[key] ?: error("This transfer expired. Try again.")
            check(now() <= source.expires) { "This transfer expired. Try again." }
            val actual = current()
            check(engine.revision() == source.queue.revision && actual.frame.index == source.queue.frame.index) {
                "The source queue or current track changed. Start the transfer again."
            }
            source.expires = now() + 180_000
            return source
        }
        fun target(): Target = targets[key]?.also {
            check(it.state == "committed" || now() <= it.expires) { "This transfer expired. Try again." }
            it.expires = now() + 180_000
        } ?: error("This transfer expired. Try again.")
        suspend fun owns(target: Target): Boolean = target.revision.isNotEmpty() && engine.revision() == target.revision
        when (operation) {
            "capabilities" -> JSONObject().put("handoffVersion", PlaybackHandoff.VERSION)
            "capture" -> {
                val existing = sources[key]
                if (existing != null) return@withLock source().queue.header()
                val queue = current()
                require(queue.tracks.size in 1..PlaybackHandoff.MAX_TRACKS) { "Choose a track before transferring playback." }
                HandoffFrame.fromJson(queue.frame.toJson(), queue.tracks.size)
                sources.entries.removeAll { now() > it.value.expires }
                check(sources.size < 4) { "Another transfer is already being prepared." }
                sources[key] = Source(queue, now() + 180_000)
                queue.header()
            }
            "page" -> {
                val source = source()
                JSONObject().put("tracks", handoffPage(source.queue.tracks, payload.getInt("offset")))
            }
            "pause" -> {
                val source = source()
                val frame = source.paused ?: engine.pause().also { source.paused = it }
                frame.toJson()
            }
            "resume" -> {
                val source = sources[key] ?: return@withLock JSONObject().put("restored", current().frame.playWhenReady)
                val actualQueue = current()
                if (engine.revision() != source.queue.revision || actualQueue.frame.index != source.queue.frame.index) {
                    return@withLock JSONObject().put("restored", source.paused == null || actualQueue.frame.playWhenReady)
                }
                val frame = source.paused
                if (frame != null && !source.resumed) {
                    val actual = current().frame
                    if (actual.playWhenReady || kotlin.math.abs(actual.positionMs - frame.positionMs) > 1_000) {
                        return@withLock JSONObject().put("restored", actual.playWhenReady)
                    }
                    engine.activate(frame)
                    source.resumed = true
                }
                JSONObject().put("restored", true)
            }
            "finish", "release" -> { sources.remove(key); state("released") }
            "begin" -> {
                targets[key]?.let { return@withLock state(it.state) }
                check(targets.values.none { it.state in setOf("receiving", "prepared", "committing") && now() <= it.expires }) {
                    "Another playback transfer is in progress."
                }
                val header = JSONObject(payload.getJSONObject("header").toString())
                val count = header.getInt("count")
                require(count in 1..PlaybackHandoff.MAX_TRACKS && header.getString("revision").matches(Regex("[a-f0-9]{64}"))) {
                    "Invalid transfer queue."
                }
                HandoffFrame.fromJson(header, count)
                require(header.optInt("repeat") in 0..2 && header.optString("playlistId").length <= 200 &&
                    header.optString("playlistName").length <= 512) { "Invalid queue settings." }
                check(!current().frame.playWhenReady) { "Pause playback on the destination device first." }
                targets.entries.removeAll { it.value.state !in setOf("prepared", "committing") || now() > it.value.expires }
                targets[key] = Target(header, now() + 180_000)
                state("receiving")
            }
            "chunk" -> {
                val target = target()
                check(target.state == "receiving") { "The destination has already prepared this queue." }
                val offset = payload.getInt("offset")
                val rows = payload.getJSONArray("tracks")
                require(rows.length() in 1..40 && rows.toString().toByteArray(Charsets.UTF_8).size <= PlaybackHandoff.PAGE_BYTES) { "Invalid queue page." }
                val tracks = (0 until rows.length()).map { HandoffTrack.fromJson(rows.getJSONObject(it)) }
                require(offset in 0..target.tracks.size && offset + tracks.size <= target.header.getInt("count")) { "Queue pages arrived out of order." }
                if (offset < target.tracks.size) {
                    require(offset + tracks.size <= target.tracks.size && target.tracks.subList(offset, offset + tracks.size) == tracks) { "A repeated queue page changed." }
                } else {
                    target.bytes += rows.toString().toByteArray(Charsets.UTF_8).size
                    require(target.bytes <= PlaybackHandoff.MAX_BYTES) { "This queue has too much metadata to transfer." }
                    target.tracks.addAll(tracks)
                }
                JSONObject().put("nextOffset", offset + tracks.size)
            }
            "prepare" -> {
                val target = target()
                if (target.state == "prepared") return@withLock state("prepared")
                check(target.state == "receiving" && target.tracks.size == target.header.getInt("count")) { "The queue transfer is incomplete." }
                val queue = HandoffQueue(target.tracks.toList(), HandoffFrame.fromJson(target.header, target.tracks.size).copy(playWhenReady = false),
                    target.header.optBoolean("shuffle"), target.header.optInt("repeat"), target.header.optString("playlistId"), target.header.optString("playlistName"))
                check(queue.revision == target.header.getString("revision")) { "The transferred queue does not match the source." }
                check(!current().frame.playWhenReady) { "Playback started on the destination. Try again after pausing it." }
                target.revision = queue.revision
                try {
                    engine.prepare(queue)
                    check(owns(target) && !current().frame.playWhenReady) { "The destination player changed while preparing." }
                    target.state = "prepared"
                } catch (error: Exception) {
                    if (owns(target)) engine.abandon()
                    target.state = "cancelled"
                    throw error
                }
                state("prepared")
            }
            "commit" -> {
                val target = target()
                if (target.state == "committed") {
                    check(owns(target)) { "Playback changed on the destination." }
                    return@withLock state("committed").put("playing", current().frame.playWhenReady)
                }
                check(target.state == "prepared" && owns(target) && !current().frame.playWhenReady) { "The destination player changed. Start the transfer again." }
                val frame = HandoffFrame.fromJson(payload.getJSONObject("frame"), target.tracks.size)
                check(frame.index == target.header.getInt("index")) { "The source changed tracks during transfer." }
                target.state = "committing"
                engine.activate(frame)
                check(owns(target) && current().frame.playWhenReady == frame.playWhenReady) { "The destination did not confirm playback." }
                target.state = "committed"
                state("committed").put("playing", frame.playWhenReady)
            }
            "status" -> {
                val target = targets[key] ?: return@withLock state("unknown")
                if (target.state == "committed" && !owns(target)) return@withLock state("unknown")
                state(target.state).put("playing", current().frame.playWhenReady)
            }
            "cancel" -> {
                val target = targets[key]
                if (target == null) {
                    return@withLock state(if (current().frame.playWhenReady) "unknown" else "cancelled")
                }
                if (target.state == "cancelled") return@withLock state(if (current().frame.playWhenReady) "unknown" else "cancelled")
                if (owns(target)) engine.abandon()
                else if (current().frame.playWhenReady) return@withLock state("unknown")
                target.state = "cancelled"
                target.tracks.clear()
                state("cancelled")
            }
            else -> error("Unknown playback transfer operation.")
        }
    }
}
