package com.maxrave.media3.history

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.util.UUID

/**
 * Local-only, outside the music library, WebView, account DB and all app backup/export paths.
 * All calls are serialized off the main thread. No file is created before the first opt-in.
 */
internal class ListeningDatabase(context: Context, private val file: File = File(context.noBackupFilesDir, "rewind.db")) :
    SQLiteOpenHelper(context, file.absolutePath, null, 1) {
    data class Config(val exists: Boolean = false, val enabled: Boolean = false, val salt: String = "")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY CHECK(id = 1), enabled INTEGER NOT NULL, salt TEXT NOT NULL)")
        db.execSQL("INSERT INTO settings VALUES(1, 0, ?)", arrayOf(UUID.randomUUID().toString()))
        db.execSQL(
            """CREATE TABLE spans (
                id TEXT PRIMARY KEY NOT NULL, play_id TEXT NOT NULL, profile TEXT NOT NULL,
                device TEXT NOT NULL, track_id TEXT NOT NULL, title TEXT NOT NULL,
                artist TEXT NOT NULL, album TEXT NOT NULL, duration_ms INTEGER,
                started_utc_ms INTEGER NOT NULL, offset_minutes INTEGER NOT NULL,
                listened_ms INTEGER NOT NULL CHECK(listened_ms > 0),
                from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL,
                downloaded INTEGER, end_reason TEXT NOT NULL
            )""",
        )
        db.execSQL("CREATE INDEX spans_by_profile_time ON spans(profile, started_utc_ms)")
        db.execSQL("CREATE INDEX spans_by_play ON spans(play_id)")
        db.execSQL(
            """CREATE TABLE transfers (
                transfer_key TEXT NOT NULL, incoming INTEGER NOT NULL,
                play_id TEXT NOT NULL, PRIMARY KEY(transfer_key, incoming)
            )""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("No listening history migration from $oldVersion to $newVersion")
    }

    fun config(): Config {
        if (!file.exists()) return Config()
        return readableDatabase.rawQuery("SELECT enabled, salt FROM settings WHERE id = 1", null).use {
            check(it.moveToFirst())
            Config(true, it.getInt(0) == 1, it.getString(1))
        }
    }

    fun enable(value: Boolean): Config {
        val db = writableDatabase
        db.execSQL("UPDATE settings SET enabled = ? WHERE id = 1", arrayOf(if (value) 1 else 0))
        return config()
    }

    fun erase(): Config {
        close()
        if (file.exists()) check(SQLiteDatabase.deleteDatabase(file) && !file.exists())
        return Config()
    }

    fun save(span: ListenSpan, device: String, downloaded: Boolean?) {
        val row = ContentValues().apply {
            put("id", span.id)
            put("play_id", span.playId)
            put("profile", span.profile)
            put("device", device)
            put("track_id", span.track.id)
            put("title", span.track.title)
            put("artist", span.track.artist)
            put("album", span.track.album)
            put("duration_ms", span.track.durationMs)
            put("started_utc_ms", span.start.utcMs)
            put("offset_minutes", span.start.offsetMinutes)
            put("listened_ms", span.listenedMs)
            put("from_ms", span.fromMs)
            put("to_ms", span.toMs)
            put("downloaded", downloaded)
            put("end_reason", span.end)
        }
        check(writableDatabase.insertWithOnConflict("spans", null, row, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }

    data class Totals(val listenedMs: Long = 0, val plays: Long = 0, val recordings: Long = 0)

    /** Count the part of each span that falls in [fromUtcMs, untilUtcMs), even across midnight. */
    fun totals(profile: String, fromUtcMs: Long, untilUtcMs: Long): Totals {
        require(fromUtcMs < untilUtcMs)
        if (!file.exists()) return Totals()
        return readableDatabase.rawQuery(
            """SELECT SUM(MIN(started_utc_ms + listened_ms, CAST(? AS INTEGER))
                            - MAX(started_utc_ms, CAST(? AS INTEGER))),
                      COUNT(DISTINCT play_id), COUNT(DISTINCT track_id)
               FROM spans
               WHERE profile = ? AND started_utc_ms < ?
                   AND started_utc_ms + listened_ms > CAST(? AS INTEGER)""",
            arrayOf(untilUtcMs.toString(), fromUtcMs.toString(), profile, untilUtcMs.toString(), fromUtcMs.toString()),
        ).use {
            check(it.moveToFirst())
            Totals(it.getLong(0), it.getLong(1), it.getLong(2))
        }
    }

    fun link(transferKey: String, incoming: Boolean, playId: String) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO transfers(transfer_key, incoming, play_id) VALUES(?, ?, ?)",
            arrayOf<Any>(transferKey, if (incoming) 1 else 0, playId),
        )
    }
}
