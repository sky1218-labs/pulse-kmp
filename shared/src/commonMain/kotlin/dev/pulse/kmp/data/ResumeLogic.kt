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
    fun outgoingAction(
        positionMs: Long,
        durationMs: Long,
        ended: Boolean,
        rememberEnabled: Boolean = true,
    ): OutgoingAction = when {
        // Recording off: write nothing and clear nothing — saved
        // positions survive for when the switch is turned back on.
        !rememberEnabled -> OutgoingAction.SKIP
        shouldClearOnSave(positionMs, durationMs, ended) -> OutgoingAction.CLEAR
        positionMs <= 0L -> OutgoingAction.SKIP
        else -> OutgoingAction.SAVE
    }

    /** The three playback-position modes offered in Settings (DECISIONS (as)); AUTO is the default. */
    enum class PositionMode {
        OFF, ASK, AUTO;

        /** OFF neither writes nor uses saved positions; ASK/AUTO record. */
        val records: Boolean get() = this != OFF

        companion object {
            /**
             * Stored value. Unset/unknown (pre-mode files) maps the
             * legacy resume-on-tap preference: on (or never touched,
             * the old default) keeps today's behaviour as AUTO; an
             * explicit off becomes ASK, whose default answer is the
             * restart those users chose, with jumping one tap away.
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
     * What landing on a track (tap, next/previous, auto-advance,
     * external skip) does under [mode]: OFF always restarts; ASK
     * prompts when the saved position is worth asking about (default
     * and timeout restart — only an explicit choice jumps); AUTO
     * jumps straight to the saved position. Near-end counts as
     * finished in every mode.
     */
    fun landing(savedMs: Long?, durationMs: Long, mode: PositionMode): Landing =
        when (mode) {
            PositionMode.OFF -> Landing(LandingAction.RESTART)
            PositionMode.ASK -> {
                val target = promptTarget(savedMs, durationMs, rememberEnabled = true)
                if (target != null) Landing(LandingAction.PROMPT, target)
                else Landing(LandingAction.RESTART)
            }
            PositionMode.AUTO -> {
                val target = resolveResume(savedMs, durationMs, resumeEnabled = true)
                if (target > 0L) Landing(LandingAction.JUMP, target)
                else Landing(LandingAction.RESTART)
            }
        }

    /** Saved positions below this are not worth asking about. */
    const val PROMPT_MIN_MS: Long = 5_000L

    /** Seconds the jump-or-restart prompt waits before defaulting to restart. */
    const val PROMPT_TIMEOUT_MS: Long = 10_000L

    /**
     * A playWhenReady=true event landing within this window after the
     * prompt was raised is the landing's own autoplay echo (the skip
     * set playWhenReady before the transition hook paused), not the
     * user answering by pressing play. Dismissing on it killed the
     * prompt before the dialog could ever show and let near-zero
     * progress overwrite the saved position (2026-12-30 field bug).
     */
    const val PROMPT_PLAY_GRACE_MS: Long = 1_000L

    fun playDismissesPrompt(promptRaisedAtMs: Long, nowMs: Long): Boolean =
        nowMs - promptRaisedAtMs > PROMPT_PLAY_GRACE_MS

    /**
     * Landing on a track (tap, next/previous, auto-advance, external
     * skip) with a saved position worth asking about: the prompt target.
     * Default is always restart from the beginning — only an explicit
     * user choice jumps here. Near-end and sub-[PROMPT_MIN_MS] positions
     * never prompt. Returns null when no prompt should show.
     */
    fun promptTarget(savedMs: Long?, durationMs: Long, rememberEnabled: Boolean): Long? {
        val target = resolveResume(savedMs, durationMs, rememberEnabled)
        return if (target >= PROMPT_MIN_MS) target else null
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
     * Drop every reference to tracks that are no longer in the library:
     * saved positions, the persisted queue and the current-track pointer.
     * Positions under a remapped duplicate id follow to the canonical id
     * (larger value wins, as in [mergePositions]).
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
     * Session restore decision: a bound player already holding the restored
     * current track (UI recreated while playback continued) must only sync
     * state — rebuilding its queue would interrupt playback.
     */
    /**
     * Session restore start position: the per-track saved position
     * (SQLite authority, kept fresh by the service-side periodic save
     * even when the UI process is gone) wins over the session file's
     * lastPositionMs, which only the UI loop updates and can be stale
     * after a long background listen. Falls back to the session value
     * when no per-track position exists.
     */
    fun restorePositionMs(
        savedPositionMs: Long?,
        sessionPositionMs: Long,
        records: Boolean,
    ): Long {
        if (!records) return 0L
        val saved = savedPositionMs ?: return sessionPositionMs.coerceAtLeast(0L)
        return saved.coerceAtLeast(0L)
    }

    /**
     * Playback-resumption start position (notification/headset after
     * process death): the per-track saved position wins over the
     * session file's lastPositionMs (stale after a background listen),
     * and a near-end position counts as finished and restarts.
     */
    fun resumptionPositionMs(
        savedPositionMs: Long?,
        sessionPositionMs: Long,
        durationMs: Long,
        records: Boolean,
    ): Long = resolveResume(
        restorePositionMs(savedPositionMs, sessionPositionMs, records),
        durationMs,
        resumeEnabled = records,
    )

    /**
     * Position to keep under a canonical id when a duplicate row folds
     * into it: the larger of the two, or null when neither exists.
     * Used to move SQLite rows before orphan cleanup deletes them.
     */
    fun remapPositionValue(duplicateMs: Long?, canonicalMs: Long?): Long? =
        listOfNotNull(duplicateMs, canonicalMs).filter { it > 0L }.maxOrNull()

    fun sessionRestoreNeedsQueue(
        playerBound: Boolean,
        snapshotCurrentId: String,
        restoredIds: List<String>,
    ): Boolean = !(playerBound && snapshotCurrentId.isNotBlank() && snapshotCurrentId in restoredIds)
}
