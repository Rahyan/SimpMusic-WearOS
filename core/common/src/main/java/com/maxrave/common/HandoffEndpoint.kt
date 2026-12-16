package com.maxrave.common

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

data class HandoffQueue(
    val tracks: List<HandoffTrack>, val frame: HandoffFrame, val shuffle: Boolean = false,
    val repeat: Int = 0, val playlistId: String = "", val playlistName: String = "",
    val shuffleOrder: List<Int> = emptyList(),
) {
    val revision: String by lazy { bridgeDigest(tracks.joinToString("\n") { it.toJson().toString() }) }
    fun header() = frame.toJson().put("count", tracks.size).put("revision", revision)
        .put("shuffle", shuffle).put("repeat", repeat).put("playlistId", playlistId.take(200))
        .put("playlistName", playlistName.take(512))
        .put("shuffleOrder", JSONArray(shuffleOrder))
}

interface HandoffPlaybackEngine {
    suspend fun capture(): HandoffQueue
    suspend fun revision(): String = capture().revision
    suspend fun identity(): String = revision()
    /** Must prepare paused, including when the previous player was already prepared. */
    suspend fun prepare(queue: HandoffQueue)
    suspend fun pause(): HandoffFrame
    /** Returns only after actual READY/playing confirmation, or throws. */
    suspend fun activate(frame: HandoffFrame)
    /** Stop a staged/committed transfer only while it still owns the current queue. */
    suspend fun abandon()
    /** Restore a previous destination queue paused, without requiring a network connection. */
    suspend fun restore(queue: HandoffQueue)
}

/** One endpoint serves either role. Owner/node scoping prevents another paired device taking over a ticket. */
class HandoffEndpoint(private val engine: HandoffPlaybackEngine, private val now: () -> Long) {
    private data class Source(val queue: HandoffQueue, val identity: String, var expires: Long,
        var paused: HandoffFrame? = null, var resumed: Boolean = false)
    private data class Target(val header: JSONObject, var expires: Long, val previous: HandoffQueue, val tracks: MutableList<HandoffTrack> = mutableListOf(),
        val previousIdentity: String, var state: String = "receiving", var revision: String = "", var identity: String = "", var bytes: Int = 0)
    private val mutex = Mutex()
    private val sources = linkedMapOf<String, Source>()
    private val targets = linkedMapOf<String, Target>()

    private val preparations = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /** Signal before acquiring a bridge/request mutex, so cancellation can interrupt prepare. */
    fun cancelPreparation(owner: String, payload: JSONObject): Boolean {
        if (payload.optString("operation") != "cancel" ||
            runCatching { PlaybackHandoff.validateRequest(payload) }.isFailure) return false
        val task = preparations[owner + ":" + payload.getString("transfer")] ?: return false
        task.cancel(CancellationException("Playback transfer cancelled"))
        return true
    }

    suspend fun execute(owner: String, payload: JSONObject): JSONObject {
        cancelPreparation(owner, payload)
        return executeSerialized(owner, payload)
    }

    private suspend fun executeSerialized(owner: String, payload: JSONObject): JSONObject = mutex.withLock {
        PlaybackHandoff.validateRequest(payload)
        val key = owner + ":" + payload.getString("transfer")
        val operation = payload.getString("operation")
        fun state(value: String) = JSONObject().put("state", value)
        suspend fun current() = engine.capture()
        suspend fun source(): Source {
            val source = sources[key] ?: error("This transfer expired. Try again.")
            check(now() <= source.expires) { "This transfer expired. Try again." }
            val actual = current()
            check(engine.identity() == source.identity && engine.revision() == source.queue.revision && actual.frame.index == source.queue.frame.index) {
                "The source queue or current track changed. Start the transfer again."
            }
            check(actual.shuffle == source.queue.shuffle && actual.repeat == source.queue.repeat && actual.shuffleOrder == source.queue.shuffleOrder) {
                "The playback order changed. Start the transfer again."
            }
            source.expires = now() + 180_000
            return source
        }
        fun target(): Target = targets[key]?.also {
            check(it.state == "committed" || now() <= it.expires) { "This transfer expired. Try again." }
            it.expires = now() + 180_000
        } ?: error("This transfer expired. Try again.")
        suspend fun owns(target: Target): Boolean = target.identity.isNotEmpty() && engine.identity() == target.identity && engine.revision() == target.revision
        when (operation) {
            "capabilities" -> JSONObject().put("handoffVersion", PlaybackHandoff.VERSION)
            "capture" -> {
                val existing = sources[key]
                if (existing != null) return@withLock source().queue.header()
                val queue = current()
                check(targets.values.none { it.state in setOf("receiving", "prepared", "committing") && now() <= it.expires }) { "Another playback transfer is in progress." }
                require(queue.tracks.size in 1..PlaybackHandoff.MAX_TRACKS) { "Choose a track before transferring playback." }
                HandoffFrame.fromJson(queue.frame.toJson(), queue.tracks.size)
                sources.entries.removeAll { now() > it.value.expires }
                check(sources.size < 4) { "Another transfer is already being prepared." }
                sources[key] = Source(queue, engine.identity(), now() + 180_000)
                queue.header()
            }
            "page" -> {
                val source = source()
                JSONObject().put("tracks", handoffPage(source.queue.tracks, payload.getInt("offset")))
            }
            "pause" -> {
                val source = source()
                check(source.paused == null || !current().frame.playWhenReady) { "Playback resumed on the source. Start the transfer again." }
                val frame = source.paused ?: engine.pause().also { source.paused = it }
                frame.toJson()
            }
            "resume" -> {
                val source = sources[key] ?: return@withLock JSONObject().put("restored", current().frame.playWhenReady)
                val actualQueue = current()
                if (engine.identity() != source.identity || engine.revision() != source.queue.revision || actualQueue.frame.index != source.queue.frame.index) {
                    return@withLock JSONObject().put("restored", source.paused == null || actualQueue.frame.playWhenReady)
                }
                val frame = source.paused
                if (frame != null && !source.resumed) {
                    val actual = current().frame
                    if (actual.playWhenReady || kotlin.math.abs(actual.positionMs - frame.positionMs) > 1_000) {
                        return@withLock JSONObject().put("restored", actual.playWhenReady)
                    }
                    if (frame.playWhenReady) engine.activate(frame)
                    source.resumed = true
                }
                JSONObject().put("restored", true)
            }
            "finish" -> {
                val source = sources[key] ?: return@withLock state("released").put("finished", false)
                val actual = current()
                if (engine.identity() != source.identity || actual.frame.index != source.queue.frame.index) return@withLock state("changed").put("finished", false)
                if (source.paused != null && actual.frame.playWhenReady) engine.pause()
                sources.remove(key)
                state("released").put("finished", source.paused != null)
            }
            "release" -> { sources.remove(key); state("released") }
            "begin" -> {
                targets[key]?.let {
                    check(it.state != "committed" || owns(it)) { "Playback changed on the destination." }
                    return@withLock state(it.state).put("revision", it.header.getString("revision")).put("playing", current().frame.playWhenReady) }
                check(sources.values.none { now() <= it.expires }) { "Another playback transfer is in progress." }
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
                val order = header.optJSONArray("shuffleOrder") ?: JSONArray()
                val indices = (0 until order.length()).map { order.getInt(it) }
                require(if (header.optBoolean("shuffle")) indices.size == count && indices.toSet() == (0 until count).toSet() else indices.isEmpty()) {
                    "The shuffle order is incomplete. Wait for the queue to load, then try again."
                }
                val previous = current()
                check(!previous.frame.playWhenReady) { "Pause playback on the destination device first." }
                targets.entries.removeAll { it.value.state !in setOf("prepared", "committing") || now() > it.value.expires }
                targets[key] = Target(header, now() + 180_000, previous, previousIdentity = engine.identity())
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
                    target.header.optBoolean("shuffle"), target.header.optInt("repeat"), target.header.optString("playlistId"), target.header.optString("playlistName"),
                    target.header.getJSONArray("shuffleOrder").let { order -> (0 until order.length()).map(order::getInt) })
                check(queue.revision == target.header.getString("revision")) { "The transferred queue does not match the source." }
                val actual = current()
                check(!actual.frame.playWhenReady && engine.identity() == target.previousIdentity &&
                    actual.frame.index == target.previous.frame.index && actual.frame.positionMs == target.previous.frame.positionMs &&
                    actual.shuffle == target.previous.shuffle && actual.repeat == target.previous.repeat) {
                    "The destination player changed. Start the transfer again."
                }
                target.revision = queue.revision
                val previousIdentity = engine.identity()
                val preparation = currentCoroutineContext()[Job]
                if (preparation != null) preparations[key] = preparation
                try {
                    engine.prepare(queue)
                    target.identity = engine.identity()
                    check(owns(target) && !current().frame.playWhenReady) { "The destination player changed while preparing." }
                    target.state = "prepared"
                } catch (error: Exception) {
                    withContext(NonCancellable) {
                        if (engine.revision() == target.revision && engine.identity() != previousIdentity) {
                            engine.abandon()
                            runCatching { engine.restore(target.previous) }
                        }
                        target.state = "cancelled"
                    }
                    throw error
                } finally {
                    if (preparation != null) preparations.remove(key, preparation)
                }
                state("prepared")
            }
            "commit" -> {
                val target = target()
                if (target.state == "committed") {
                    check(owns(target)) { "Playback changed on the destination." }
                    return@withLock state("committed").put("playing", current().frame.playWhenReady).put("newlyCommitted", false)
                }
                check(target.state == "prepared" && owns(target) && !current().frame.playWhenReady) { "The destination player changed. Start the transfer again." }
                val frame = HandoffFrame.fromJson(payload.getJSONObject("frame"), target.tracks.size)
                check(frame.index == target.header.getInt("index")) { "The source changed tracks during transfer." }
                target.state = "committing"
                engine.activate(frame)
                check(owns(target) && current().frame.playWhenReady == frame.playWhenReady) { "The destination did not confirm playback." }
                target.state = "committed"
                state("committed").put("playing", frame.playWhenReady).put("newlyCommitted", true)
            }
            "status" -> {
                val target = targets[key] ?: return@withLock state("unknown")
                if (target.state == "committed" && !owns(target)) return@withLock state("unknown")
                state(target.state).put("playing", current().frame.playWhenReady)
            }
            "cancel", "expire" -> {
                val target = targets[key]
                if (target == null) {
                    return@withLock state(if (current().frame.playWhenReady) "unknown" else "cancelled")
                }
                // A timer queued before commit must never undo confirmed playback.
                // Explicit cancellation still handles an uncertain commit safely.
                if (operation == "expire" && target.state == "committed") return@withLock state("committed")
                if (target.state == "cancelled") return@withLock state(if (current().frame.playWhenReady) "unknown" else "cancelled")
                if (owns(target)) {
                    engine.abandon()
                    runCatching { engine.restore(target.previous) }
                }
                else if (current().frame.playWhenReady) return@withLock state("unknown")
                target.state = "cancelled"
                target.tracks.clear()
                state("cancelled")
            }
            else -> error("Unknown playback transfer operation.")
        }
    }
}
