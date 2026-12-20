package com.maxrave.media3.history

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Keep the version-one fixture unchanged when adding the next Rewind schema. */
class RewindStorageTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun path() = File(context.noBackupFilesDir, "test-rewind-" + UUID.randomUUID() + ".db")
    private val start = 1_514_764_800_000L
    private val song = ListenTrack("abcdefghijk", "Midnight City", "M83", "Hurry Up, We're Dreaming", 243_000)
    private val first = ListenSpan("one", "play", "guest", song, ListenTime(0, start, -360), 0, 60000, 60000, "interrupted")

    @Test fun eightYearsOfPlaysWithPausesAndOverwrittenCheckpoints() {
        val file = path()
        val store = ListeningDatabase(context, file)
        val perDay = 32
        val days = 2922
        val elapsed = SystemClock.elapsedRealtime()
        try {
            store.enable(true)
            val db = store.writableDatabase
            val rows = days * perDay
            val recordings = List(12_000) { n ->
                ListenTrack(n.toString().padStart(11, 'a'), "Song $n", "Artist ${n % 307}", "Album ${n % 973}", 240_000)
            }
            val profile = "b".repeat(64)
            var retainedMs = 0L
            var otherMs = 0L
            var count = 0L
            for (block in 0 until days step 30) {
                db.beginTransaction()
                try {
                    for (day in block until minOf(block + 30, days)) repeat(perDay) { item ->
                        val n = day * perDay + item
                        val time = start + day * 86_400_000L + item * 300_000L
                        val play = n.toString().padStart(36, 'p')
                        val duration = (n % 209 + 30) * 1000L
                        val owner = if (day % 11 == 10) "guest" else profile
                        val row = ListenSpan(n.toString().padStart(36, 's'), play, owner,
                            recordings[n % recordings.size], ListenTime(0, time, -360), 0, duration, duration, "skip")
                        if (duration > 60_000L) store.save(row.copy(toMs = 60_000, listenedMs = 60_000, end = "interrupted"), "watch", true)
                        store.save(row, "watch", n % 3 == 0)
                        val extra = if (item == 0) 7000L else 0L
                        if (extra > 0) store.save(row.copy(id = play, start = ListenTime(0, time + duration + 8000, -360),
                            listenedMs = extra, fromMs = duration, toMs = duration + extra), "watch", true)
                        if (owner == profile) { retainedMs += duration + extra; count++ } else otherMs += duration + extra
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            store.close()
            assertTrue(store.config().enabled)
            val query = SystemClock.elapsedRealtime()
            val all = store.totals(profile, start, start + days * 86_400_000L)
            val queryMs = SystemClock.elapsedRealtime() - query
            assertEquals(ListeningDatabase.Totals(retainedMs, count, 12000), all)
            assertEquals(otherMs, store.totals("guest", start, start + days * 86_400_000L).listenedMs)
            val recent = SystemClock.elapsedRealtime()
            assertEquals(32L, store.totals(profile, start + (days - 1) * 86_400_000L, start + days * 86_400_000L).plays)
            Log.i("RewindCheck", "plays=$rows spans=${rows+days} bytes=${file.length()} lifetimeMs=$queryMs dayMs=${SystemClock.elapsedRealtime()-recent} totalMs=${SystemClock.elapsedRealtime()-elapsed}")
            assertTrue(store.readableDatabase.isDatabaseIntegrityOk)
        } finally {
            store.erase()
        }
    }

    @Test fun fullDatabasePreservesCommittedListeningAndCanBeErased() {
        val file = path()
        val store = ListeningDatabase(context, file)
        try {
            store.enable(true)
            store.save(first, "watch", null)
            val db = store.writableDatabase
            db.setMaximumSize(file.length())
            var full = false
            try {
                repeat(100) { n -> store.save(first.copy(id = "new$n", track = song.copy(title = "X".repeat(512))), "watch", true) }
            } catch (_: SQLiteFullException) { full = true }
            assertTrue("The isolated SQLite file should have reached its page limit", full)
            store.close()
            assertTrue(store.readableDatabase.isDatabaseIntegrityOk)
            assertTrue(store.totals("guest", start, start + 60_000).listenedMs >= 60_000)
            assertFalse(store.enable(false).enabled)
            store.erase()
            assertFalse(file.exists())
        } finally { store.erase() }
    }

    @Test fun interruptedReplacementRetainsTheLastSuccessfulCheckpoint() {
        val store = ListeningDatabase(context, path())
        try {
            store.enable(true)
            store.save(first, "watch", false)
            store.writableDatabase.beginTransaction()
            try {
                store.save(first.copy(listenedMs = 200_000, end = "completed"), "watch", false)
                // Simulate an interrupted transaction by leaving it uncommitted.
            } finally { store.writableDatabase.endTransaction() }
            store.close()
            assertEquals(ListeningDatabase.Totals(60_000, 1, 1), store.totals("guest", 0, Long.MAX_VALUE))
        } finally { store.erase() }
    }

    @Test fun versionOneHistoryIsReadableAfterAnUpdateForEveryConsentState() {
        for (enabled in listOf(0, 1)) {
            val file = path()
            val store = ListeningDatabase(context, file)
            try {
                // Frozen SQL from 0.4.1. Build the old file without calling the current onCreate.
                SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                    db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY CHECK(id = 1), enabled INTEGER NOT NULL, salt TEXT NOT NULL)")
                    db.execSQL("INSERT INTO settings VALUES(1, $enabled, 'old-salt')")
                    db.execSQL("""CREATE TABLE spans (id TEXT PRIMARY KEY NOT NULL, play_id TEXT NOT NULL,
                        profile TEXT NOT NULL, device TEXT NOT NULL, track_id TEXT NOT NULL, title TEXT NOT NULL,
                        artist TEXT NOT NULL, album TEXT NOT NULL, duration_ms INTEGER, started_utc_ms INTEGER NOT NULL,
                        offset_minutes INTEGER NOT NULL, listened_ms INTEGER NOT NULL CHECK(listened_ms > 0),
                        from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL, downloaded INTEGER, end_reason TEXT NOT NULL)""")
                    db.execSQL("CREATE INDEX spans_by_profile_time ON spans(profile, started_utc_ms)")
                    db.execSQL("CREATE INDEX spans_by_play ON spans(play_id)")
                    db.execSQL("""CREATE TABLE transfers (transfer_key TEXT NOT NULL, incoming INTEGER NOT NULL,
                        play_id TEXT NOT NULL, PRIMARY KEY(transfer_key, incoming))""")
                    db.execSQL("INSERT INTO transfers VALUES ('example',1,'play')")
                    db.execSQL("INSERT INTO spans VALUES('one','play','guest','watch','abcdefghijk','Song','Artist','Album',240000,$start,-360,60000,0,60000,NULL,'interrupted')")
                    db.version = 1
                }
                assertEquals(ListeningDatabase.Config(true, enabled == 1, "old-salt"), store.config())
                assertEquals(ListeningDatabase.Totals(60000, 1, 1), store.totals("guest", start, start + 120000))
                store.readableDatabase.rawQuery("SELECT count(*) FROM transfers JOIN spans USING(play_id)", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(1, it.getInt(0))
                }
                store.erase()
                assertFalse(store.config().exists)
                assertEquals(ListeningDatabase.Totals(), store.totals("guest", 0, Long.MAX_VALUE))
                assertFalse(file.exists())
            } finally { store.erase() }
        }
    }
}
