package com.maxrave.media3.history

import android.net.Uri
import android.os.SystemClock.elapsedRealtime
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.AccountProfileKey
import com.maxrave.common.ListeningProfiles
import com.maxrave.domain.manager.DataStoreManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic music and profiles only. No account, remote service or audible output. */
@androidx.annotation.OptIn(UnstableApi::class)
class ListeningHistoryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun path() = File(context.noBackupFilesDir, "test-rewind-${UUID.randomUUID()}.db")

    private suspend fun ListeningHistory.ready() =
        withTimeout(5_000) { state.first { !it.busy } }.also { assertFalse(it.error) }

    @Test fun skippingTheInvitationSurvivesRestartWithoutCreatingHistory() = runBlocking {
        val file = path()
        val prefsName = file.name + "-intro"
        val prefs = context.getSharedPreferences(prefsName, 0)
        val db = ListeningDatabase(context, file)
        try {
            val history = ListeningHistory(prefs) { db }
            assertTrue(history.ready().showInvitation)
            assertFalse(file.exists())
            withContext(Dispatchers.Main) {
                history.dismissInvitation()
                history.acceptInvitation() // a stale tap must never undo a dismissal
            }
            assertEquals(ListeningHistoryState(), history.ready())
            assertEquals(ListeningHistoryState(), ListeningHistory(prefs) { db }.ready())
            assertFalse(file.exists())
            withContext(Dispatchers.Main) { history.setEnabled(true) }
            assertTrue(history.ready().enabled)
        } finally {
            db.erase()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun acceptingTheInvitationIsLocalAndPausingOrErasingNeverAsksAgain() = runBlocking {
        val file = path()
        val prefsName = file.name + "-intro"
        val prefs = context.getSharedPreferences(prefsName, 0)
        val db = ListeningDatabase(context, file)
        try {
            val history = ListeningHistory(prefs) { db }
            assertTrue(history.ready().showInvitation)
            withContext(Dispatchers.Main) {
                history.acceptInvitation()
                history.acceptInvitation()
            }
            assertEquals(ListeningHistoryState(enabled = true, hasStore = true), history.ready())
            assertTrue(file.exists())
            // A preview installation could already have a history but no invitation flag.
            prefs.edit().clear().commit()
            assertFalse(ListeningHistory(prefs) { db }.ready().showInvitation)
            withContext(Dispatchers.Main) { history.setEnabled(false) }
            assertFalse(history.ready().enabled)
            prefs.edit().clear().commit()
            val paused = ListeningHistory(prefs) { db }
            assertEquals(ListeningHistoryState(hasStore = true), paused.ready())
            withContext(Dispatchers.Main) { paused.deleteHistory() }
            assertEquals(ListeningHistoryState(), paused.ready())
            assertEquals(ListeningHistoryState(), ListeningHistory(prefs) { db }.ready())
            assertFalse(file.exists())
        } finally {
            db.erase()
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun optInIsLocalAndStableAndCheckpointsAreIdempotent() {
        val file = path()
        val store = ListeningDatabase(context, file)
        try {
            assertFalse(store.config().exists)
            assertEquals(ListeningDatabase.Totals(), store.totals("guest", 0, 10))
            assertFalse(file.exists())
            val original = store.enable(true)
            assertTrue(original.enabled)
            val span = ListenSpan("span", "play", "guest", ListenTrack("ABCDEFGHIJK", "Song", "Band", "Record", null),
                ListenTime(40, 1000, -360), 0, 60_000, 60_000, "interrupted")
            store.save(span, "watch", null)
            store.save(span.copy(listenedMs = 67_000, end = "pause"), "watch", true)
            store.link("transfer", false, "play")
            store.link("transfer", false, "play")
            store.close()
            assertEquals(original, store.config())
            assertFalse(store.enable(false).enabled)
            store.readableDatabase.rawQuery("""
                SELECT listened_ms, end_reason, downloaded, offset_minutes, device, duration_ms
                FROM spans JOIN transfers USING(play_id)
            """, null).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(67_000L, it.getLong(0))
                assertEquals("pause", it.getString(1))
                assertEquals(1, it.getInt(2))
                assertEquals(-360, it.getInt(3))
                assertEquals("watch", it.getString(4))
                assertTrue(it.isNull(5))
            }
            store.erase()
            assertFalse(file.exists())
            assertNotEquals(original.salt, store.enable(true).salt)
            assertEquals(0, store.rows("spans"))
        } finally { store.erase() }
    }

    @Test fun totalsClipSpansAtBothEdgesAndCountResumesOnlyOncePerProfile() {
        val store = ListeningDatabase(context, path())
        try {
            store.enable(true)
            val span = ListenSpan("first", "p1", "guest", ListenTrack("ABCDEFGHIJK", "", "", "", null),
                ListenTime(0, 1000, 0), 0, 3000, 3000, "pause")
            store.save(span, "watch", true)
            store.save(span.copy(id = "resume", start = ListenTime(4000, 5000, 0)), "watch", true)
            store.save(span.copy(id = "repeat", playId = "p2", start = ListenTime(7000, 8000, 0)), "watch", true)
            store.save(span.copy(id = "other", playId = "p3", profile = "private"), "watch", true)
            assertEquals(ListeningDatabase.Totals(4000, 1, 1), store.totals("guest", 2000, 7000))
            assertEquals(ListeningDatabase.Totals(9000, 2, 1), store.totals("guest", 0, 12_000))
            assertEquals(ListeningDatabase.Totals(3000, 1, 1), store.totals("private", 0, 12_000))
            assertEquals(ListeningDatabase.Totals(), store.totals("guest", 4000, 5000))
        } finally { store.erase() }
    }

    private fun ListeningDatabase.rows(table: String): Int =
        readableDatabase.rawQuery("SELECT count(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) }

    @Test fun localPlayerRecordsOnlyWhileOptedInAndErasureWinsOverPendingWrites() = runBlocking {
        val file = path()
        val db = ListeningDatabase(context, file)
        val history = ListeningHistory { db }
        val audio = silentWav()
        val player = withContext(Dispatchers.Main) {
            ExoPlayer.Builder(context).build().apply {
                volume = 0f
                setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(audio)).setMediaId("ABCDEFGHIJK")
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("Song").setArtist("Artist").build()).build())
                prepare()
            }
        }
        // Opt-in and a profile change both attach a listener asynchronously. Wait for it rather
        // than counting device startup time as part of the expected playback interval.
        val attached = Channel<Unit>(Channel.UNLIMITED)
        val observedPlayer = object : ForwardingPlayer(player) {
            override fun addListener(listener: Player.Listener) {
                super.addListener(listener)
                attached.trySend(Unit)
            }
        }
        suspend fun awaitRecorder() {
            withTimeout(10_000) { attached.receive() }
            // The initial sample runs on Main immediately after addListener returns.
            withContext(Dispatchers.Main) { Unit }
        }
        val selected = MutableStateFlow(emptyList<AccountProfileKey>())
        val login = MutableStateFlow(DataStoreManager.FALSE)
        val cacheStalled = CompletableDeferred<Unit>()
        val releaseCache = java.util.concurrent.CountDownLatch(1)
        val stallCache = java.util.concurrent.atomic.AtomicBoolean(false)
        suspend fun setting(action: () -> Unit) {
            withContext(Dispatchers.Main) { action() }
            assertFalse(withTimeout(5000) { history.state.first { !it.busy } }.error)
        }
        suspend fun awaitPlayer(ready: () -> Boolean) = withTimeout(10_000) {
            while (!withContext(Dispatchers.Main) { ready() }) delay(20)
        }
        try {
            setting {
                history.attach(observedPlayer, "phone", ListeningProfiles { selected }, login) {
                    if (stallCache.get()) {
                        cacheStalled.complete(Unit)
                        releaseCache.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    false
                }
            }
            awaitPlayer { player.playbackState == Player.STATE_READY }
            withContext(Dispatchers.Main) { player.play() }
            awaitPlayer { player.isPlaying }
            delay(250)
            assertFalse(file.exists())
            val beforeConsent = elapsedRealtime()
            setting { history.setEnabled(true) }
            awaitRecorder()
            val active = elapsedRealtime()
            delay(600)
            val beforeSeek = withContext(Dispatchers.Main) {
                elapsedRealtime().also { player.seekTo(10_000) }
            }
            awaitPlayer { player.isPlaying && player.currentPosition >= 10_000 }
            val resumed = elapsedRealtime()
            delay(300)
            val beforePause = elapsedRealtime()
            withContext(Dispatchers.Main) {
                player.pause()
                history.handoff(JSONObject().put("operation", "pause").put("transfer", "transfer123456789"), JSONObject())
            }
            val maximum = elapsedRealtime() - beforeConsent
            val minimum = (beforeSeek - active) + (beforePause - resumed)
            // Media3 delivers its batched pause event after pause() returns. The handoff
            // row alone does not mean that the post-seek span has reached SQLite yet.
            withTimeout(10_000) {
                while (db.rows("transfers") != 1 || !db.readableDatabase.rawQuery(
                        "SELECT 1 FROM spans WHERE end_reason='pause' AND from_ms >= 10000", null,
                    ).use { it.moveToFirst() }) delay(25)
            }
            db.readableDatabase.rawQuery(
                "SELECT sum(listened_ms),count(DISTINCT play_id),max(from_ms),min(profile) FROM spans", null,
            ).use {
                assertTrue(it.moveToFirst())
                val listened = it.getLong(0)
                assertTrue("Recorded $listened ms, expected $minimum..$maximum ms across the seek", listened in minimum..maximum)
                assertEquals(1, it.getInt(1))
                assertTrue(it.getLong(2) >= 10_000)
                assertEquals("guest", it.getString(3))
            }
            val profile = AccountProfileKey("listener@example.invalid", "channel")
            selected.value = listOf(profile)
            login.value = DataStoreManager.TRUE
            awaitRecorder()
            withContext(Dispatchers.Main) {
                val transfer = JSONObject().put("operation", "commit").put("transfer", "incoming123456789")
                history.handoff(transfer, JSONObject().put("newlyCommitted", true))
                history.handoff(transfer, JSONObject().put("newlyCommitted", false))
            }
            assertEquals(1, db.rows("transfers"))
            withContext(Dispatchers.Main) { player.play() }
            awaitPlayer { player.isPlaying }
            delay(350)
            setting { history.setEnabled(false) }
            val count = db.rows("spans")
            assertEquals(2, db.rows("transfers"))
            db.readableDatabase.rawQuery(
                "SELECT DISTINCT profile FROM spans JOIN transfers USING(play_id) WHERE incoming = 1", null,
            ).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertNotEquals("guest", it.getString(0))
            }
            db.readableDatabase.rawQuery("SELECT DISTINCT profile FROM spans", null).use {
                assertEquals(2, it.count)
                while (it.moveToNext()) assertFalse(it.getString(0).contains("@"))
            }
            withContext(Dispatchers.Main) { player.pause() }
            delay(200)
            assertEquals(count, db.rows("spans"))
            stallCache.set(true)
            setting { history.setEnabled(true) }
            awaitRecorder()
            withContext(Dispatchers.Main) { player.play() }
            awaitPlayer { player.isPlaying }
            withTimeout(5000) { cacheStalled.await() }
            delay(200)
            // A stalled download lookup must never delay an opt-out or discard listening time.
            setting { history.setEnabled(false) }
            db.readableDatabase.rawQuery("SELECT count(*) FROM spans WHERE downloaded IS NULL", null).use {
                assertTrue(it.moveToFirst())
                assertTrue(it.getInt(0) > 0)
            }
            setting { history.setEnabled(true) }
            awaitRecorder()
            delay(200)
            // Optional download metadata should never hold deletion behind a cache lock.
            setting { history.deleteHistory() }
            releaseCache.countDown()
            withContext(Dispatchers.Main) { player.pause() }
            delay(300)
            assertFalse(history.state.value.enabled)
            assertFalse(file.exists())
        } finally {
            releaseCache.countDown()
            withContext(Dispatchers.Main) {
                history.detach(observedPlayer)
                player.release()
            }
            db.erase()
            audio.delete()
        }
    }

    private fun silentWav(): File {
        val bytes = 30 * 16_000
        val buffer = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        return File.createTempFile("rewind-", ".wav", context.cacheDir).apply { writeBytes(buffer.array()) }
    }
}
