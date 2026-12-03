package dev.pulse.kmp.data

/**
 * Resume-position rules, mirroring the Flutter original (v1.0.2 fix).
 *
 * The 1.0.1 bug: while the playback service was still binding,
 * `PlaybackStore.snapshot()` reported the pending queue item with
 * position 0, and the ViewModel unconditionally persisted that 0 over
 * the saved resume position. The Flutter original guarded this with
 * `_resumePositionGuard`; these pure functions are the KMP equivalent
 * and are unit-tested in commonTest.
 */
object ResumeLogic {

    /** Remaining time at/below which a track counts as finished. */
    const val NEAR_END_MS: Long = 1_000L

    /**
     * Whether a snapshot may be persisted at all. A snapshot taken
     * before the player is bound (pending queue placeholder) must
     * never overwrite a saved position.
     */
    fun mayPersist(playerBound: Boolean, currentId: String): Boolean =
        playerBound && currentId.isNotBlank()

    /**
     * Resume guard: after a seek/restore to [guardPositionMs] for
     * [guardTrackId], the player briefly reports positions below the
     * target (0 while buffering). Those reports must not be saved
     * until playback passes the target (+1s of slack, as in Flutter).
     */
    fun guardBlocksSave(
        guardTrackId: String?,
        guardPositionMs: Long,
        snapshotTrackId: String,
        snapshotPositionMs: Long,
        ended: Boolean,
    ): Boolean {
        if (guardTrackId == null || guardTrackId != snapshotTrackId) return false
        if (ended) return false
        return snapshotPositionMs < guardPositionMs + 1_000L &&
            snapshotPositionMs < guardPositionMs
    }

    /** True once playback has moved past the guard target (+1s slack). */
    fun guardSatisfied(guardPositionMs: Long, snapshotPositionMs: Long): Boolean =
        snapshotPositionMs >= guardPositionMs + 1_000L

    /**
     * Flutter rule: a saved position is used as-is (no 5s/10s
     * thresholds). Only a position within [NEAR_END_MS] of a known
     * duration counts as finished and restarts from 0. Unknown
     * duration (0, e.g. MediaStore without a duration) still resumes;
     * the player clamps against its real duration.
     */
    fun resolveResume(savedMs: Long?, durationMs: Long, resumeEnabled: Boolean): Long {
        if (!resumeEnabled) return 0L
        val saved = savedMs ?: return 0L
        if (saved <= 0L) return 0L
        if (durationMs > 0L && saved >= durationMs - NEAR_END_MS) return 0L
        return saved
    }

    /**
     * Save-side near-end rule: when the remaining time is within
     * [NEAR_END_MS] (or the track ended), the saved position is
     * cleared instead of stored, so the next tap starts from 0.
     */
    fun shouldClearOnSave(positionMs: Long, durationMs: Long, ended: Boolean): Boolean {
        if (ended) return true
        return durationMs > 0L && durationMs - positionMs <= NEAR_END_MS
    }

    /**
     * JSON→SQLite migration merge: per track keep the larger saved
     * position (the further-along one). playback-state.json is the
     * primary source, library.json the fallback; taking the max
     * means neither copy can rewind the other.
     */
    fun mergePositions(primary: Map<String, Long>, fallback: Map<String, Long>): Map<String, Long> {
        val merged = fallback.toMutableMap()
        for ((id, pos) in primary) {
            val existing = merged[id]
            if (existing == null || pos > existing) merged[id] = pos
        }
        return merged.filterValues { it > 0L }
    }

    /**
     * Pure playlist-removal / library-removal sync used by the shared
     * track menu: removing a track from a playlist only drops the id
     * (the file and library entry stay); removing from the library
     * drops the track, every playlist reference and its saved
     * position. Kept pure so the sync rules are unit-tested.
     */
    fun removeFromPlaylist(data: LibraryData, playlistId: String, trackId: String): LibraryData =
        data.copy(
            playlists = data.playlists.map { p ->
                if (p.id == playlistId) p.copy(trackIds = p.trackIds.filter { it != trackId }) else p
            },
        )

    fun removeFromLibrary(data: LibraryData, trackId: String): LibraryData =
        data.copy(
            tracks = data.tracks.filter { it.id != trackId },
            playlists = data.playlists.map { p -> p.copy(trackIds = p.trackIds.filter { it != trackId }) },
            positions = data.positions - trackId,
        )
}
