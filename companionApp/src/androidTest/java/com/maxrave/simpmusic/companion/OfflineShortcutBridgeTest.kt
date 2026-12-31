package com.maxrave.simpmusic.companion

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.*
import com.maxrave.common.WearCompanionBridge as Bridge
import com.maxrave.simpmusic.companion.bridge.getConnectedNodes
import com.maxrave.simpmusic.companion.bridge.requestWatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Requires NativeDownloadRecoveryTest.stagePairedFixture on the isolated watch installation. */
class OfflineShortcutBridgeTest {
    @Test fun partialPlaylistStartsAndCopiesAcrossDevices(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("pairedOffline") == "true")
        check(context.packageName == "io.github.rahyan.simpmusicwear.offline.dev" &&
            args.getString("expectedModel") == Build.MODEL)
        val node = getConnectedNodes(context).single().id
        val item = CatalogItem(CatalogKind.PLAYLIST, "PLshortcutFixture", "Saved songs")
        val id = System.currentTimeMillis()
        suspend fun request(action: String, payload: JSONObject = JSONObject()): JSONObject {
            val reply = checkNotNull(requestWatch(context, node, action, payload, 35_000)) { "No reply to $action" }
            check(reply.ok) { "Rejected $action " + payload.optString("operation") }
            return reply.data?.let { JSONObject(it) } ?: JSONObject()
        }
        suspend fun tools(payload: JSONObject) = request(Bridge.ACTION_MUSIC_TOOLS, payload)
        fun command(op: MusicToolOperation) = JSONObject().put("operation", op.name).put("id", id)
            .put("paged", true).put("item", item.toJson())
        suspend fun state() = request(Bridge.ACTION_PLAYBACK_STATE).getJSONObject("playback")
        request(Bridge.ACTION_CATALOG_COMMAND, JSONObject().put("item", item.toJson()).put("command", CatalogCommand.PLAY.name))
        try {
            suspend fun awaitPlayback(index: Int): JSONObject = withTimeout(32_000) {
                var current = state()
                while (!current.getBoolean("isPlaying") || current.getLong("positionMs") <= 0 ||
                    current.getInt("currentIndex") != index) {
                    delay(350)
                    current = state()
                }
                assertEquals(31, current.getInt("queueSize"))
                current
            }
            val first = awaitPlayback(0)
            val revision = first.getString("queueRevision")
            val rows = first.getJSONArray("queue")
            fun jump(index: Int) = JSONObject().put("command", Bridge.REMOTE_QUEUE_PLAY)
                .put("queueRevision", revision).put("videoId", rows.getJSONObject(index).getString("videoId"))
                .put("index", index)
            suspend fun reject(payload: JSONObject) {
                val result = checkNotNull(requestWatch(context, node, Bridge.ACTION_REMOTE, payload, 30_000))
                assertFalse("Stale player command accepted", result.ok)
            }
            reject(jump(2).put("queueRevision", "stale"))
            reject(jump(2).put("videoId", "wrong-entry"))
            // Seek near the end of the first AAC file and let the player advance into Opus.
            request(Bridge.ACTION_REMOTE, JSONObject().put("command", Bridge.REMOTE_SEEK)
                .put("videoId", first.getString("videoId")).put("positionMs", 13_000))
            assertEquals(rows.getJSONObject(1).getString("videoId"), awaitPlayback(1).getString("videoId"))
            request(Bridge.ACTION_REMOTE, jump(30))
            assertEquals(first.getString("videoId"), awaitPlayback(30).getString("videoId"))
            request(Bridge.ACTION_REMOTE, JSONObject().put("command", Bridge.REMOTE_PREPARE_OFFLINE)
                .put("queueRevision", revision).put("chargingOnly", true))
            val pack = request(Bridge.ACTION_PLAYBACK_STATE).getJSONObject("offlinePack")
            assertEquals(31, pack.getInt("ready"))
            val playSaved = JSONObject().put("command", Bridge.REMOTE_PLAY_OFFLINE)
            reject(playSaved.put("packRevision", "stale"))
            request(Bridge.ACTION_REMOTE, playSaved.put("packRevision", pack.getString("revision")))
            assertEquals(revision, awaitPlayback(0).getString("queueRevision"))
        } finally {
            if (state().optBoolean("isPlaying")) request(Bridge.ACTION_REMOTE, JSONObject().put("command", Bridge.REMOTE_PLAY_PAUSE))
        }
        val preview = tools(command(MusicToolOperation.PREVIEW_PLAYLIST_ADD))
        assertTrue(preview.getBoolean("partial"))
        assertEquals(31, preview.getInt("count"))
        var page = tools(command(MusicToolOperation.CREATE_PLAYLIST).put("title", "Paired copy").put("tracks", JSONArray()))
        repeat(4) {
            val add = command(MusicToolOperation.ADD_TO_PLAYLIST).put("revision", page.getString("revision"))
                .put("sourceRevision", preview.getString("sourceRevision"))
            assertEquals(31, tools(add).getInt("added"))
            page = tools(command(MusicToolOperation.PLAYLIST))
        }
        val snapshot = readPlaylistPages(page) { tools(it) }
        assertEquals(124, snapshot.getJSONArray("tracks").length())
        val changed = tools(command(MusicToolOperation.SAVE_PLAYLIST).put("title", "Paired edit")
            .put("revision", snapshot.getString("revision")).put("order", JSONArray(listOf(123, 0, 100))))
        assertEquals(3, changed.getInt("total"))
        tools(command(MusicToolOperation.DELETE_PLAYLIST).put("revision", changed.getString("revision")))
    }
}
