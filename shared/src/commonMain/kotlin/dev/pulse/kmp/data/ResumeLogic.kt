package dev.pulse.kmp.data

/** Resume-position rules. Unbound/pending snapshots must never overwrite a saved position. */
object ResumeLogic {

    const val NEAR_END_MS: Long = 1_000L

    /** A pre-bind snapshot (pending placeholder) must never overwrite a saved position. */
    fun mayPersist(playerBound: Boolean, currentId: String): Boolean =
        playerBound && currentId.isNotBlank()

    /**
     * After seek/restore the player briefly reports below-target positions;
     * don't save until the report reaches the target. Blocks and satisfied
     * are exact complements — no dead zone where neither holds and a stale
     * guard lingers to block a later legitimate rewind.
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
        return snapshotPositionMs < guardPositionMs
    }

    fun guardSatisfied(guardPositionMs: Long, snapshotPositionMs: Long): Boolean =
        snapshotPositionMs >= guardPositionMs

    /** Saved position used as-is; only within [NEAR_END_MS] of a known duration counts as finished. Unknown duration still resumes. */
    fun resolveResume(savedMs: Long?, durationMs: Long, resumeEnabled: Boolean): Long {
        if (!resumeEnabled) return 0L
        val saved = savedMs ?: return 0L
        if (saved <= 0L) return 0L
        if (durationMs > 0L && saved >= durationMs) return 0L
        // Near-end counts as finished only when the track is longer than the
        // window; a sub-second track must still resume mid-track.
        if (durationMs > NEAR_END_MS && saved >= durationMs - NEAR_END_MS) return 0L
        return saved
    }

    /** Near-end/ended: clear instead of storing, so the next tap starts from 0. */
    fun shouldClearOnSave(positionMs: Long, durationMs: Long, ended: Boolean): Boolean {
        if (ended) return true
        return durationMs > 0L && durationMs - positionMs <= NEAR_END_MS
    }

    /** What to do with an outgoing track's position at a switch/pause event. */
    enum class OutgoingAction { SAVE, CLEAR, SKIP }

    /**
     * Outgoing-position decision for track switches and pauses from ANY
     * controller (in-app, notification, lock screen, headset): ended or
     * near-end clears; a zero/negative position never overwrites a saved
     * one (a track restarted at 0 by a skip must not erase its resume
     * point); anything else saves.
     */
    fun outgoingAction(positionMs: Long, durationMs: Long, ended: Boolean): OutgoingAction = when {
        shouldClearOnSave(positionMs, durationMs, ended) -> OutgoingAction.CLEAR
        positionMs <= 0L -> OutgoingAction.SKIP
        else -> OutgoingAction.SAVE
    }

    /** Migration merge: per track keep the larger position so neither copy rewinds the other. */
    fun mergePositions(primary: Map<String, Long>, fallback: Map<String, Long>): Map<String, Long> {
        val merged = fallback.toMutableMap()
        for ((id, pos) in primary) {
            val existing = merged[id]
            if (existing == null || pos > existing) merged[id] = pos
        }
        return merged.filterValues { it > 0L }
    }

    /** Playlist removal drops only the id; library removal drops track + references + saved position. */
    fun removeFromPlaylist(
        data: LibraryData,
        playlistId: String,
        trackId: String,
        now: Long = 0L,
    ): LibraryData =
        data.copy(
            playlists = data.playlists.map { p ->
                if (p.id == playlistId && trackId in p.trackIds) {
                    p.copy(
                        trackIds = p.trackIds.filter { it != trackId },
                        updatedAt = if (now > 0L) now else p.updatedAt,
                    )
                } else {
                    p
                }
            },
        )

    fun removeFromLibrary(data: LibraryData, trackId: String, now: Long = 0L): LibraryData =
        data.copy(
            tracks = data.tracks.filter { it.id != trackId },
            playlists = data.playlists.map { p ->
                if (trackId in p.trackIds) {
                    p.copy(
                        trackIds = p.trackIds.filter { it != trackId },
                        updatedAt = if (now > 0L) now else p.updatedAt,
                    )
                } else {
                    p
                }
            },
            positions = data.positions - trackId,
            // Session must not keep pointing at a deleted track.
            lastQueueIds = data.lastQueueIds.filter { it != trackId },
            lastCurrentId = if (data.lastCurrentId == trackId) "" else data.lastCurrentId,
            lastPositionMs = if (data.lastCurrentId == trackId) 0L else data.lastPositionMs,
        )

    /**
     * Session restore decision: a bound player already holding the restored
     * current track (UI recreated while playback continued) must only sync
     * state — rebuilding its queue would interrupt playback.
     */
    fun sessionRestoreNeedsQueue(
        playerBound: Boolean,
        snapshotCurrentId: String,
        restoredIds: List<String>,
    ): Boolean = !(playerBound && snapshotCurrentId.isNotBlank() && snapshotCurrentId in restoredIds)
}
