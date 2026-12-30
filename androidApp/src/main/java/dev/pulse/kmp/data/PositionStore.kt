package dev.pulse.kmp.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Playback resume positions in framework SQLite (docs/DECISIONS.md (m)):
 * zero added dependencies/APK growth. SQLite is the authority for positions;
 * playback-state.json keeps only session state. Upgrades are additive-only.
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
        // Additive-only migrations: never drop user positions. Guard new statements with `if (oldVersion < N)`.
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
     * Delete positions whose track left the library (rescan reconciliation,
     * DECISIONS (bb)). Chunked NOT IN so large libraries stay under
     * SQLite's bound-variable limit. Returns rows deleted.
     */
    fun deleteOrphans(liveIds: Set<String>): Int {
        val db = writableDatabase
        if (liveIds.isEmpty()) return db.delete("playback_position", null, null)
        var deleted = 0
        db.beginTransaction()
        try {
            // Materialize orphan ids first: deleting chunk by chunk with
            // NOT IN (chunk) would erase rows live in later chunks.
            val orphans = mutableListOf<String>()
            db.query(
                "playback_position", arrayOf("track_id"), null, null, null, null, null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    if (id !in liveIds) orphans += id
                }
            }
            for (chunk in orphans.chunked(400)) {
                val placeholders = chunk.joinToString(",") { "?" }
                deleted += db.delete(
                    "playback_position", "track_id IN ($placeholders)", chunk.toTypedArray(),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return deleted
    }

    /** Remove every saved position (clear-library / clear-all-data). */
    fun clearAll() {
        writableDatabase.delete("playback_position", null, null)
    }

    /**
     * Merge JSON positions into SQLite, keeping the larger value per track.
     * Runs on every launch: the table may already hold a row written by the
     * playback service before the UI ever migrated, and skipping then would
     * strand every other JSON position forever. Returns rows changed.
     */
    fun migratePositions(merged: Map<String, Long>): Int {
        if (merged.isEmpty()) return 0
        val existing = getAll()
        var changed = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            for ((id, pos) in merged) {
                if (id.isBlank() || pos <= 0L) continue
                if ((existing[id] ?: 0L) >= pos) continue
                val values = ContentValues().apply {
                    put("track_id", id)
                    put("position_ms", pos)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("playback_position", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                changed++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return changed
    }

    /** Kept for callers written against the old name; now merges unconditionally. */
    fun migrateIfEmpty(merged: Map<String, Long>): Int = migratePositions(merged)

    companion object {
        const val DB_NAME = "pulse.db"
        const val DB_VERSION = 1

        @Volatile
        private var instance: PositionStore? = null

        /** One helper per process: repeated helpers leak connections and lock each other out. */
        fun getInstance(context: Context): PositionStore =
            instance ?: synchronized(this) {
                instance ?: PositionStore(context.applicationContext).also { instance = it }
            }
    }
}
