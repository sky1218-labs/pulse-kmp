package dev.pulse.kmp.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Playback resume positions in framework SQLite (v1.0.2).
 *
 * Selection (docs/DECISIONS.md (m)): one table, four operations.
 * Android's built-in SQLiteOpenHelper covers this with zero added
 * dependencies and zero APK growth, so it beats SQLDelight/Room
 * here under the project's native-first, smallest-APK principle.
 * SQLite is the authority for positions; playback-state.json keeps
 * only session state (last queue / current track).
 *
 * Schema v1: playback_position(track_id PK, position_ms, updated_at).
 * track_id is the stable Scanner SHA-256 path hash (= Track.id).
 * Upgrades are additive-only (see onUpgrade).
 */
class PositionStore(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE playback_position (" +
                "track_id TEXT NOT NULL PRIMARY KEY, " +
                "position_ms INTEGER NOT NULL, " +
                "updated_at INTEGER NOT NULL)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive-only migrations: never drop user positions.
        // v1 is the first schema; future versions add statements here
        // guarded by `if (oldVersion < N)`.
    }

    /** Insert or replace one track's position (single-row write). */
    fun upsert(trackId: String, positionMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (trackId.isBlank() || positionMs <= 0L) return
        val values = ContentValues().apply {
            put("track_id", trackId)
            put("position_ms", positionMs)
            put("updated_at", nowMs)
        }
        writableDatabase.insertWithOnConflict(
            "playback_position", null, values, SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun get(trackId: String): Long? {
        readableDatabase.query(
            "playback_position", arrayOf("position_ms"), "track_id = ?",
            arrayOf(trackId), null, null, null,
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    fun getAll(): Map<String, Long> {
        val out = mutableMapOf<String, Long>()
        readableDatabase.query(
            "playback_position", arrayOf("track_id", "position_ms"),
            null, null, null, null, null,
        ).use { cursor ->
            while (cursor.moveToNext()) out[cursor.getString(0)] = cursor.getLong(1)
        }
        return out
    }

    /** Near-end / finished: the row is deleted (next tap starts at 0). */
    fun delete(trackId: String) {
        writableDatabase.delete("playback_position", "track_id = ?", arrayOf(trackId))
    }

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM playback_position", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    /**
     * One-time JSON→SQLite migration: when the table is empty, import
     * the merged legacy positions. The JSON files are left untouched
     * as the backup; returns how many rows were imported.
     */
    fun migrateIfEmpty(merged: Map<String, Long>): Int {
        if (count() > 0 || merged.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            for ((id, pos) in merged) {
                if (pos <= 0L) continue
                val values = ContentValues().apply {
                    put("track_id", id)
                    put("position_ms", pos)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("playback_position", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return count()
    }

    companion object {
        const val DB_NAME = "pulse.db"
        const val DB_VERSION = 1
    }
}
