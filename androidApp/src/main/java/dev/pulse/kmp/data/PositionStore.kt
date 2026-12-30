package dev.pulse.kmp.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Resume positions in framework SQLite (DECISIONS (m)): the position
 * authority, zero added dependencies. Upgrades are additive-only.
 */
class PositionStore(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE $TABLE_NAME (" +
                "$COLUMN_TRACK_ID TEXT NOT NULL PRIMARY KEY, " +
                "$COLUMN_POSITION_MS INTEGER NOT NULL, " +
                "$COLUMN_UPDATED_AT INTEGER NOT NULL)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive-only: never drop positions; guard new steps with oldVersion.
    }

    fun upsert(trackId: String, positionMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (trackId.isBlank() || positionMs <= 0L) return
        writableDatabase.insertWithOnConflict(
            TABLE_NAME, null, positionValues(trackId, positionMs, nowMs),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun positionValues(trackId: String, positionMs: Long, updatedAtMs: Long) =
        ContentValues().apply {
            put(COLUMN_TRACK_ID, trackId)
            put(COLUMN_POSITION_MS, positionMs)
            put(COLUMN_UPDATED_AT, updatedAtMs)
        }

    fun get(trackId: String): Long? {
        readableDatabase.query(
            TABLE_NAME, arrayOf(COLUMN_POSITION_MS), "$COLUMN_TRACK_ID = ?",
            arrayOf(trackId), null, null, null,
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    fun getAll(): Map<String, Long> {
        val positionsByTrackId = mutableMapOf<String, Long>()
        readableDatabase.query(
            TABLE_NAME, arrayOf(COLUMN_TRACK_ID, COLUMN_POSITION_MS),
            null, null, null, null, null,
        ).use { cursor ->
            while (cursor.moveToNext()) positionsByTrackId[cursor.getString(0)] = cursor.getLong(1)
        }
        return positionsByTrackId
    }

    fun delete(trackId: String) {
        writableDatabase.delete(TABLE_NAME, "$COLUMN_TRACK_ID = ?", arrayOf(trackId))
    }

    // Rescan reconciliation (DECISIONS (bb)); returns rows deleted.
    // Chunked to stay under SQLite's bound-variable limit.
    fun deleteOrphans(liveTrackIds: Set<String>): Int {
        val database = writableDatabase
        if (liveTrackIds.isEmpty()) return database.delete(TABLE_NAME, null, null)
        var deletedCount = 0
        database.beginTransaction()
        try {
            // Materialize orphans first: chunked NOT IN would erase rows
            // that are live in later chunks.
            val orphanTrackIds = mutableListOf<String>()
            database.query(
                TABLE_NAME, arrayOf(COLUMN_TRACK_ID), null, null, null, null, null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val trackId = cursor.getString(0)
                    if (trackId !in liveTrackIds) orphanTrackIds += trackId
                }
            }
            for (chunk in orphanTrackIds.chunked(DELETE_CHUNK_SIZE)) {
                val placeholders = chunk.joinToString(",") { "?" }
                deletedCount += database.delete(
                    TABLE_NAME, "$COLUMN_TRACK_ID IN ($placeholders)", chunk.toTypedArray(),
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        return deletedCount
    }

    fun clearAll() {
        writableDatabase.delete(TABLE_NAME, null, null)
    }

    // Merge JSON positions in, keeping the larger per track. Runs every
    // launch: the service may write rows before the UI migrates, and
    // skipping then would strand the remaining JSON positions.
    fun migratePositions(jsonPositions: Map<String, Long>): Int {
        if (jsonPositions.isEmpty()) return 0
        val existingPositions = getAll()
        var changedCount = 0
        val database = writableDatabase
        database.beginTransaction()
        try {
            val nowMs = System.currentTimeMillis()
            for ((trackId, positionMs) in jsonPositions) {
                if (trackId.isBlank() || positionMs <= 0L) continue
                if ((existingPositions[trackId] ?: 0L) >= positionMs) continue
                database.insertWithOnConflict(
                    TABLE_NAME, null, positionValues(trackId, positionMs, nowMs),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                changedCount++
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        return changedCount
    }

    companion object {
        private const val DB_NAME = "pulse.db"
        private const val DB_VERSION = 1
        private const val TABLE_NAME = "playback_position"
        private const val COLUMN_TRACK_ID = "track_id"
        private const val COLUMN_POSITION_MS = "position_ms"
        private const val COLUMN_UPDATED_AT = "updated_at"
        private const val DELETE_CHUNK_SIZE = 400

        @Volatile
        private var instance: PositionStore? = null

        // One helper per process: extras leak connections and lock each other out.
        fun getInstance(context: Context): PositionStore =
            instance ?: synchronized(this) {
                instance ?: PositionStore(context.applicationContext).also { instance = it }
            }
    }
}
