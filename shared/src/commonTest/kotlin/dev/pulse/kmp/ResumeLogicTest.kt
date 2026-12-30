package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.PlaybackStateData
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class ResumeLogicTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun unboundSnapshotMayNotPersist() {
        assertFalse(ResumeLogic.mayPersist(playerBound = false, currentId = "t1"))
        assertFalse(ResumeLogic.mayPersist(playerBound = true, currentId = ""))
        assertTrue(ResumeLogic.mayPersist(playerBound = true, currentId = "t1"))
    }

    @Test
    fun guardBlocksEarlyZeroReportsUntilPastTarget() {
        assertTrue(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 0, ended = false))
        assertTrue(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 29_500, ended = false))
        assertFalse(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 30_500, ended = false))
        assertFalse(ResumeLogic.guardBlocksSave("t1", 30_000, "other", 0, ended = false))
        assertFalse(ResumeLogic.guardBlocksSave(null, 0, "t1", 0, ended = false))
        assertTrue(ResumeLogic.guardSatisfied(30_000, 31_000))
        // No dead zone: reaching the target satisfies, below it blocks.
        assertTrue(ResumeLogic.guardSatisfied(30_000, 30_000))
        assertTrue(ResumeLogic.guardSatisfied(30_000, 30_500))
        assertFalse(ResumeLogic.guardSatisfied(30_000, 29_999))
    }

    @Test
    fun resumeUsesSavedPositionWithoutThresholds() {
        assertEquals(3_000L, ResumeLogic.resolveResume(3_000, 8_000, resumeEnabled = true))
        assertEquals(2_000L, ResumeLogic.resolveResume(2_000, 180_000, resumeEnabled = true))
        assertEquals(45_000L, ResumeLogic.resolveResume(45_000, 0, resumeEnabled = true))
        assertEquals(0L, ResumeLogic.resolveResume(179_500, 180_000, resumeEnabled = true))
        assertEquals(0L, ResumeLogic.resolveResume(null, 180_000, resumeEnabled = true))
        assertEquals(0L, ResumeLogic.resolveResume(45_000, 180_000, resumeEnabled = false))
        assertEquals(0L, ResumeLogic.resolveResume(0, 180_000, resumeEnabled = true))
    }

    @Test
    fun nearEndClearsOnSave() {
        assertTrue(ResumeLogic.shouldClearOnSave(179_500, 180_000, ended = false))
        assertTrue(ResumeLogic.shouldClearOnSave(10_000, 180_000, ended = true))
        assertFalse(ResumeLogic.shouldClearOnSave(100_000, 180_000, ended = false))
        assertFalse(ResumeLogic.shouldClearOnSave(100_000, 0, ended = false))
    }

    @Test
    fun outgoingActionSavesClearsOrSkips() {
        // Mid-track switch: save the outgoing position.
        assertEquals(
            ResumeLogic.OutgoingAction.SAVE,
            ResumeLogic.outgoingAction(100_000, 180_000, ended = false),
        )
        // Unknown duration still saves (long files report duration late).
        assertEquals(
            ResumeLogic.OutgoingAction.SAVE,
            ResumeLogic.outgoingAction(100_000, 0, ended = false),
        )
        // Played to the end (auto-advance): clear so the next tap starts at 0.
        assertEquals(
            ResumeLogic.OutgoingAction.CLEAR,
            ResumeLogic.outgoingAction(179_900, 180_000, ended = true),
        )
        // Near-end counts as finished.
        assertEquals(
            ResumeLogic.OutgoingAction.CLEAR,
            ResumeLogic.outgoingAction(179_500, 180_000, ended = false),
        )
        // Restarted at 0 by a skip: never overwrite the saved resume point.
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(0, 180_000, ended = false),
        )
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(-5, 180_000, ended = false),
        )
        // Ended wins over the zero rule (a finished track clears even at 0 report).
        assertEquals(
            ResumeLogic.OutgoingAction.CLEAR,
            ResumeLogic.outgoingAction(0, 180_000, ended = true),
        )
    }

    @Test
    fun oldPlaybackStateWithoutSchemaVersionDecodes() {
        val legacy = """{"positions":{"t1":12345},"lastQueueIds":["t1"],"lastCurrentId":"t1","lastPositionMs":12345}"""
        val decoded = json.decodeFromString(PlaybackStateData.serializer(), legacy)
        assertEquals(1, decoded.schemaVersion)
        assertEquals(12_345L, decoded.positions["t1"])
        val again = json.decodeFromString(
            PlaybackStateData.serializer(),
            json.encodeToString(PlaybackStateData.serializer(), decoded),
        )
        assertEquals(decoded, again)
    }

    @Test
    fun oldLibraryWithoutNewFieldsDecodes() {
        val legacy = """{"schemaVersion":1,"tracks":[{"id":"t1","path":"/m/a.mp3","title":"A"}],"playlists":[],"settings":{},"positions":{"t1":9000},"lastQueueIds":[],"lastCurrentId":"","lastPositionMs":0}"""
        val decoded = json.decodeFromString(LibraryData.serializer(), legacy)
        assertEquals(9_000L, decoded.positions["t1"])
        assertEquals("", decoded.tracks[0].contentUri)
    }

    @Test
    fun mergePositionsKeepsLargerPerTrack() {
        val primary = mapOf("t1" to 9_000L, "t2" to 1_000L)
        val fallback = mapOf("t1" to 5_000L, "t3" to 7_000L, "t4" to 0L)
        assertEquals(
            mapOf("t1" to 9_000L, "t2" to 1_000L, "t3" to 7_000L),
            ResumeLogic.mergePositions(primary, fallback),
        )
        assertEquals(emptyMap(), ResumeLogic.mergePositions(emptyMap(), emptyMap()))
    }

    @Test
    fun removeFromPlaylistKeepsLibraryAndFile() {
        val data = LibraryData(
            tracks = listOf(Track(id = "t1", path = "/m/a.mp3", title = "A")),
            playlists = listOf(Playlist(id = "p1", name = "P", trackIds = listOf("t1", "t2"))),
            positions = mapOf("t1" to 5_000L),
        )
        val after = ResumeLogic.removeFromPlaylist(data, "p1", "t1")
        assertEquals(listOf("t2"), after.playlists[0].trackIds)
        assertEquals(1, after.tracks.size)
        assertEquals(5_000L, after.positions["t1"])
    }

    @Test
    fun removeFromLibrarySyncsPlaylistsAndPositions() {
        val data = LibraryData(
            tracks = listOf(
                Track(id = "t1", path = "/m/a.mp3", title = "A"),
                Track(id = "t2", path = "/m/b.mp3", title = "B"),
            ),
            playlists = listOf(Playlist(id = "p1", name = "P", trackIds = listOf("t1", "t2"))),
            positions = mapOf("t1" to 5_000L, "t2" to 7_000L),
        )
        val after = ResumeLogic.removeFromLibrary(data, "t1")
        assertEquals(listOf("t2"), after.tracks.map { it.id })
        assertEquals(listOf("t2"), after.playlists[0].trackIds)
        assertEquals(mapOf("t2" to 7_000L), after.positions)
    }

    @Test
    fun shortTrackStillResumes() {
        assertEquals(100L, ResumeLogic.resolveResume(100, 800, resumeEnabled = true))
        assertEquals(0L, ResumeLogic.resolveResume(800, 800, resumeEnabled = true))
        assertEquals(0L, ResumeLogic.resolveResume(900, 800, resumeEnabled = true))
    }

    @Test
    fun removeFromLibraryClearsSessionAndBumpsUpdatedAt() {
        val data = LibraryData(
            tracks = listOf(
                Track(id = "t1", path = "/m/a.mp3", title = "A"),
                Track(id = "t2", path = "/m/b.mp3", title = "B"),
            ),
            playlists = listOf(
                Playlist(id = "p1", name = "P", trackIds = listOf("t1", "t2"), updatedAt = 1L),
                Playlist(id = "p2", name = "Q", trackIds = listOf("t2"), updatedAt = 1L),
            ),
            positions = mapOf("t1" to 5_000L),
            lastQueueIds = listOf("t1", "t2"),
            lastCurrentId = "t1",
            lastPositionMs = 5_000L,
        )
        val after = ResumeLogic.removeFromLibrary(data, "t1", now = 99L)
        assertEquals(listOf("t2"), after.lastQueueIds)
        assertEquals("", after.lastCurrentId)
        assertEquals(0L, after.lastPositionMs)
        assertEquals(99L, after.playlists[0].updatedAt)
        assertEquals(1L, after.playlists[1].updatedAt)
        val afterPlaylist = ResumeLogic.removeFromPlaylist(data, "p1", "t1", now = 77L)
        assertEquals(77L, afterPlaylist.playlists[0].updatedAt)
    }

    @Test
    fun sessionRestoreSkipsBoundPlayerHoldingCurrentTrack() {
        assertFalse(
            ResumeLogic.sessionRestoreNeedsQueue(true, "t2", listOf("t1", "t2")),
        )
        assertTrue(
            ResumeLogic.sessionRestoreNeedsQueue(false, "t2", listOf("t1", "t2")),
        )
        assertTrue(
            ResumeLogic.sessionRestoreNeedsQueue(true, "other", listOf("t1", "t2")),
        )
        assertTrue(
            ResumeLogic.sessionRestoreNeedsQueue(true, "", listOf("t1", "t2")),
        )
    }

    @Test
    fun positionModeDefaultsToAutoAndOldJsonStillReads() {
        val fresh = dev.pulse.kmp.data.Settings()
        assertEquals(
            ResumeLogic.PositionMode.AUTO,
            ResumeLogic.PositionMode.fromStored(fresh.playbackPositionMode, fresh.resumePlaybackOnTrackTap),
        )
        // Pre-mode file: unset mode keeps pre-mode behaviour (auto jump).
        val old = json.decodeFromString<dev.pulse.kmp.data.Settings>("{\"autoResume\":false}")
        assertFalse(old.autoResume)
        assertEquals(
            ResumeLogic.PositionMode.AUTO,
            ResumeLogic.PositionMode.fromStored(old.playbackPositionMode, old.resumePlaybackOnTrackTap),
        )
        // Legacy explicit opt-out of resume-on-tap maps to ask (default restart).
        val optedOut = json.decodeFromString<dev.pulse.kmp.data.Settings>(
            "{\"resumePlaybackOnTrackTap\":false}",
        )
        assertEquals(
            ResumeLogic.PositionMode.ASK,
            ResumeLogic.PositionMode.fromStored(
                optedOut.playbackPositionMode, optedOut.resumePlaybackOnTrackTap,
            ),
        )
        // Explicit stored mode wins over the legacy preference.
        assertEquals(ResumeLogic.PositionMode.OFF, ResumeLogic.PositionMode.fromStored("off", true))
        assertEquals(ResumeLogic.PositionMode.ASK, ResumeLogic.PositionMode.fromStored("ask", true))
        assertEquals(ResumeLogic.PositionMode.AUTO, ResumeLogic.PositionMode.fromStored("auto", false))
        assertEquals(ResumeLogic.PositionMode.AUTO, ResumeLogic.PositionMode.fromStored("bogus", true))
    }

    @Test
    fun landingFollowsTheThreeModes() {
        val off = ResumeLogic.PositionMode.OFF
        val ask = ResumeLogic.PositionMode.ASK
        val auto = ResumeLogic.PositionMode.AUTO
        // OFF: never jumps, never asks — even with a saved position.
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.RESTART),
            ResumeLogic.landing(45_000, 180_000, off),
        )
        assertFalse(off.records)
        assertTrue(ask.records)
        assertTrue(auto.records)
        // ASK: prompts only for a saved position worth asking about;
        // no saved position means no prompt and a plain restart.
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.PROMPT, 45_000),
            ResumeLogic.landing(45_000, 180_000, ask),
        )
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.RESTART),
            ResumeLogic.landing(null, 180_000, ask),
        )
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.RESTART),
            ResumeLogic.landing(4_999, 180_000, ask),
        )
        // AUTO: jumps straight there, even under the prompt threshold;
        // nothing saved or near-end restarts.
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.JUMP, 45_000),
            ResumeLogic.landing(45_000, 180_000, auto),
        )
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.JUMP, 3_000),
            ResumeLogic.landing(3_000, 180_000, auto),
        )
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.RESTART),
            ResumeLogic.landing(null, 180_000, auto),
        )
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.RESTART),
            ResumeLogic.landing(179_500, 180_000, auto),
        )
    }

    @Test
    fun promptOnlyForSavedPositionsWorthAsking() {
        assertEquals(
            45_000L,
            ResumeLogic.promptTarget(45_000, 180_000, rememberEnabled = true),
        )
        // Under 5s: no prompt, restart from the beginning.
        assertEquals(null, ResumeLogic.promptTarget(4_999, 180_000, rememberEnabled = true))
        assertEquals(5_000L, ResumeLogic.promptTarget(5_000, 180_000, rememberEnabled = true))
        // Near-end counts as finished: no prompt.
        assertEquals(null, ResumeLogic.promptTarget(179_500, 180_000, rememberEnabled = true))
        assertEquals(null, ResumeLogic.promptTarget(null, 180_000, rememberEnabled = true))
        assertEquals(10_000L, ResumeLogic.PROMPT_TIMEOUT_MS)
    }

    @Test
    fun recordingOffNeitherSavesClearsNorResumes() {
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(45_000, 180_000, ended = false, rememberEnabled = false),
        )
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(180_000, 180_000, ended = true, rememberEnabled = false),
        )
        assertEquals(
            null,
            ResumeLogic.promptTarget(45_000, 180_000, rememberEnabled = false),
        )
        assertEquals(0L, ResumeLogic.resolveResume(45_000, 180_000, resumeEnabled = false))
    }

    @Test
    fun seventeenHourTrackPositionsAreExact() {
        // 17h = 61,200,000ms: save/read/landing arithmetic is Long
        // milliseconds end to end, no ratio or Float anywhere.
        val duration = 17L * 3600 * 1000
        val saved = 12L * 3600 * 1000 + 34L * 60 * 1000 + 56_000L
        assertEquals(61_200_000L, duration)
        assertEquals(saved, ResumeLogic.resolveResume(saved, duration, resumeEnabled = true))
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.JUMP, saved),
            ResumeLogic.landing(saved, duration, ResumeLogic.PositionMode.AUTO),
        )
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.PROMPT, saved),
            ResumeLogic.landing(saved, duration, ResumeLogic.PositionMode.ASK),
        )
        assertEquals(saved, ResumeLogic.promptTarget(saved, duration, rememberEnabled = true))
        assertEquals(
            ResumeLogic.OutgoingAction.SAVE,
            ResumeLogic.outgoingAction(saved, duration, ended = false),
        )
        assertFalse(ResumeLogic.shouldClearOnSave(saved, duration, ended = false))
        // Near the end of a 17h file still counts as finished.
        assertEquals(0L, ResumeLogic.resolveResume(duration - 500, duration, resumeEnabled = true))
        // Guard at long-file scale: below-target reports block, reaching it satisfies.
        assertTrue(ResumeLogic.guardBlocksSave("t", saved, "t", saved - 1, ended = false))
        assertTrue(ResumeLogic.guardSatisfied(saved, saved))
    }

    @Test
    fun restorePrefersSavedPositionOverStaleSession() {
        // Long background listen with the UI process gone: the service
        // kept the per-track position fresh, the session file did not.
        val fresh = 12L * 3600 * 1000
        val stale = 3L * 3600 * 1000
        assertEquals(fresh, ResumeLogic.restorePositionMs(fresh, stale, records = true))
        // A deliberate rewind saved per-track also wins over the session.
        assertEquals(stale, ResumeLogic.restorePositionMs(stale, fresh, records = true))
        assertEquals(stale, ResumeLogic.restorePositionMs(null, stale, records = true))
        assertEquals(0L, ResumeLogic.restorePositionMs(fresh, stale, records = false))
        assertEquals(0L, ResumeLogic.restorePositionMs(null, -5L, records = true))
    }

    @Test
    fun landingAutoplayEchoDoesNotDismissPrompt() {
        // The skip's own playWhenReady=true echo arrives right after
        // the prompt is raised; only a later deliberate play answers.
        assertEquals(false, ResumeLogic.playDismissesPrompt(10_000, 10_000))
        assertEquals(false, ResumeLogic.playDismissesPrompt(10_000, 10_999))
        assertEquals(true, ResumeLogic.playDismissesPrompt(10_000, 11_001))
        assertEquals(true, ResumeLogic.playDismissesPrompt(10_000, 14_000))
    }
}
