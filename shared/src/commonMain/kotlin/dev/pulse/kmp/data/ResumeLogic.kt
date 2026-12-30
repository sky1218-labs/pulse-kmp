package dev.pulse.kmp.data

/** Resume-position rules. Unbound/pending snapshots must never overwrite a saved position. */
object ResumeLogic {

    const val NEAR_END_MS: Long = 1_000L

    fun mayPersist(isPlayerBound: Boolean, currentId: String): Boolean =
        isPlayerBound && currentId.isNotBlank()

    /**
     * After seek/restore the player briefly reports below-target
     * positions; don't save until it reaches the target. Blocks and
     * satisfied are exact complements, so no stale guard lingers.
     */
    fun guardBlocksSave(
        guardTrackId: String?,
        guardPositionMs: Long,
        snapshotTrackId: String,
        snapshotPositionMs: Long,
        hasEnded: Boolean,
    ): Boolean {
        if (guardTrackId == null || guardTrackId != snapshotTrackId) return false
        if (hasEnded) return false
        return snapshotPositionMs < guardPositionMs
    }

    fun guardSatisfied(guardPositionMs: Long, snapshotPositionMs: Long): Boolean =
        snapshotPositionMs >= guardPositionMs

    /** Saved position used as-is; only within [NEAR_END_MS] of a known duration counts as finished. Unknown duration still resumes. */
    fun resolveResume(savedPositionMs: Long?, durationMs: Long, resumeEnabled: Boolean): Long {
        if (!resumeEnabled) return 0L
        val saved = savedPositionMs ?: return 0L
        if (saved <= 0L) return 0L
        if (durationMs > 0L && saved >= durationMs) return 0L
        // Near-end is finished only past the window; a sub-second
        // track must still resume mid-track.
        if (durationMs > NEAR_END_MS && saved >= durationMs - NEAR_END_MS) return 0L
        return saved
    }

    /** Near-end/ended: clear instead of storing, so the next tap starts from 0. */
    fun shouldClearOnSave(positionMs: Long, durationMs: Long, hasEnded: Boolean): Boolean {
        if (hasEnded) return true
        return durationMs > 0L && durationMs - positionMs <= NEAR_END_MS
    }

    /** What to do with an outgoing track's position at a switch/pause event. */
    enum class OutgoingAction { SAVE, CLEAR, SKIP }

    /**
     * Outgoing-position decision for switches/pauses from any
     * controller: ended or near-end clears, zero never overwrites a
     * saved position, anything else saves.
     */
    fun outgoingAction(
        positionMs: Long,
        durationMs: Long,
        hasEnded: Boolean,
        rememberEnabled: Boolean = true,
    ): OutgoingAction = when {
        // Recording off: saved positions survive for re-enabling.
        !rememberEnabled -> OutgoingAction.SKIP
        shouldClearOnSave(positionMs, durationMs, hasEnded) -> OutgoingAction.CLEAR
        positionMs <= 0L -> OutgoingAction.SKIP
        else -> OutgoingAction.SAVE
    }

    /** The three playback-position modes offered in Settings (DECISIONS (as)); AUTO is the default. */
    enum class PositionMode {
        OFF, ASK, AUTO;

        /** OFF neither writes nor uses saved positions; ASK/AUTO record. */
        val recordsPositions: Boolean get() = this != OFF

        companion object {
            /**
             * Stored value. Unset/unknown (pre-mode files) maps the
             * legacy resume-on-tap preference: on becomes AUTO, an
             * explicit off becomes ASK (default restart, jump offered).
             */
            fun fromStored(
                value: String?,
                legacyResumeOnTrackTap: Boolean = true,
            ): PositionMode = when (value?.lowercase()) {
                "off" -> OFF
                "ask" -> ASK
                "auto" -> AUTO
                else -> if (legacyResumeOnTrackTap) AUTO else ASK
            }
        }
    }

    enum class LandingAction { RESTART, PROMPT, JUMP }

    data class Landing(val action: LandingAction, val targetMs: Long = 0L)

    /**
     * Landing on a track under [mode]: OFF restarts, ASK prompts when
     * the saved position is worth asking about, AUTO jumps. Near-end
     * counts as finished in every mode.
     */
    fun landing(savedPositionMs: Long?, durationMs: Long, mode: PositionMode): Landing =
        when (mode) {
            PositionMode.OFF -> Landing(LandingAction.RESTART)
            PositionMode.ASK -> {
                val target = promptTarget(savedPositionMs, durationMs, rememberEnabled = true)
                if (target != null) Landing(LandingAction.PROMPT, target)
                else Landing(LandingAction.RESTART)
            }
            PositionMode.AUTO -> {
                val target = resolveResume(savedPositionMs, durationMs, resumeEnabled = true)
                if (target > 0L) Landing(LandingAction.JUMP, target)
                else Landing(LandingAction.RESTART)
            }
        }

    /** Saved positions below this are not worth asking about. */
    const val PROMPT_MIN_MS: Long = 5_000L

    /** Seconds the jump-or-restart prompt waits before defaulting to restart. */
    const val PROMPT_TIMEOUT_MS: Long = 10_000L

    /**
     * A playWhenReady=true event within this window of the prompt is
     * the landing's own autoplay echo, not the user answering;
     * dismissing on it killed the prompt before it could show.
     */
    const val PROMPT_PLAY_GRACE_MS: Long = 1_000L

    fun playDismissesPrompt(promptRaisedAtMs: Long, nowMs: Long): Boolean =
        nowMs - promptRaisedAtMs > PROMPT_PLAY_GRACE_MS

    /**
     * Prompt target for a landing track, or null when no prompt should
     * show (near-end and sub-[PROMPT_MIN_MS] positions never prompt).
     */
    fun promptTarget(savedPositionMs: Long?, durationMs: Long, rememberEnabled: Boolean): Long? {
        val target = resolveResume(savedPositionMs, durationMs, rememberEnabled)
        return if (target >= PROMPT_MIN_MS) target else null
    }

    /** Migration merge: per track keep the larger position so neither copy rewinds the other. */
    fun mergePositions(primary: Map<String, Long>, fallback: Map<String, Long>): Map<String, Long> {
        val merged = fallback.toMutableMap()
        for ((id, positionMs) in primary) {
            val existingPositionMs = merged[id]
            if (existingPositionMs == null || positionMs > existingPositionMs) {
                merged[id] = positionMs
            }
        }
        return merged.filterValues { it > 0L }
    }

    /** Playlist removal drops only the id; library removal drops track + references + saved position. */
    fun removeFromPlaylist(
        data: LibraryData,
        playlistId: String,
        trackId: String,
        nowMs: Long = 0L,
    ): LibraryData =
        data.copy(
            playlists = data.playlists.map { playlist ->
                if (playlist.id == playlistId && trackId in playlist.trackIds) {
                    playlist.copy(
                        trackIds = playlist.trackIds.filter { it != trackId },
                        updatedAt = if (nowMs > 0L) nowMs else playlist.updatedAt,
                    )
                } else {
                    playlist
                }
            },
        )

    fun removeFromLibrary(data: LibraryData, trackId: String, nowMs: Long = 0L): LibraryData =
        data.copy(
            tracks = data.tracks.filter { it.id != trackId },
            playlists = data.playlists.map { playlist ->
                if (trackId in playlist.trackIds) {
                    playlist.copy(
                        trackIds = playlist.trackIds.filter { it != trackId },
                        updatedAt = if (nowMs > 0L) nowMs else playlist.updatedAt,
                    )
                } else {
                    playlist
                }
            },
            positions = data.positions - trackId,
            // Session must not keep pointing at a deleted track.
            lastQueueIds = data.lastQueueIds.filter { it != trackId },
            lastCurrentId = if (data.lastCurrentId == trackId) "" else data.lastCurrentId,
            lastPositionMs = if (data.lastCurrentId == trackId) 0L else data.lastPositionMs,
        )

    /**
     * Drop references to tracks no longer in the library. Positions
     * under a remapped duplicate id follow to the canonical id.
     */
    fun pruneOrphans(
        data: LibraryData,
        liveIds: Set<String>,
        idRemap: Map<String, String> = emptyMap(),
    ): LibraryData {
        val remappedPositions = mergePositions(
            data.positions.filterKeys { it in liveIds },
            data.positions
                .filterKeys { it in idRemap }
                .mapKeys { (id, _) -> idRemap.getValue(id) }
                .filterKeys { it in liveIds },
        )
        val queueIds = data.lastQueueIds
            .map { idRemap[it] ?: it }
            .filter { it in liveIds }
            .distinct()
        val currentId = (idRemap[data.lastCurrentId] ?: data.lastCurrentId)
            .takeIf { it in liveIds } ?: ""
        return data.copy(
            positions = remappedPositions,
            lastQueueIds = queueIds,
            lastCurrentId = currentId,
            lastPositionMs = if (currentId.isBlank()) 0L else data.lastPositionMs,
        )
    }

    /**
     * Session restore start position: the per-track saved position
     * (SQLite authority, kept fresh by the service) wins over the
     * session file's lastPositionMs, stale after a background listen.
     */
    fun restorePositionMs(
        savedPositionMs: Long?,
        sessionPositionMs: Long,
        recordsPositions: Boolean,
    ): Long {
        if (!recordsPositions) return 0L
        val saved = savedPositionMs ?: return sessionPositionMs.coerceAtLeast(0L)
        return saved.coerceAtLeast(0L)
    }

    /** Resumption start position after process death; near-end restarts. */
    fun resumptionPositionMs(
        savedPositionMs: Long?,
        sessionPositionMs: Long,
        durationMs: Long,
        recordsPositions: Boolean,
    ): Long = resolveResume(
        restorePositionMs(savedPositionMs, sessionPositionMs, recordsPositions),
        durationMs,
        resumeEnabled = recordsPositions,
    )

    /** Larger of duplicate/canonical positions, for moving SQLite rows before orphan cleanup. */
    fun remapPositionValue(duplicateMs: Long?, canonicalMs: Long?): Long? =
        listOfNotNull(duplicateMs, canonicalMs).filter { it > 0L }.maxOrNull()

    /**
     * False when a bound player already holds the restored current
     * track (UI recreated mid-playback): sync state only, rebuilding
     * the queue would interrupt playback.
     */
    fun sessionRestoreNeedsQueue(
        isPlayerBound: Boolean,
        snapshotCurrentId: String,
        restoredIds: List<String>,
    ): Boolean = !(isPlayerBound && snapshotCurrentId.isNotBlank() && snapshotCurrentId in restoredIds)
}
