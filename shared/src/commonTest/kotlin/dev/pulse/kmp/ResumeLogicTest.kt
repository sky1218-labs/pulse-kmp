package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.PlaybackStateData
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.Settings
import dev.pulse.kmp.data.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResumeLogicTest {

    @Test
    fun unboundSnapshotMayNotPersist() {
        assertFalse(ResumeLogic.mayPersist(isPlayerBound = false, currentId = "t1"))
        assertFalse(ResumeLogic.mayPersist(isPlayerBound = true, currentId = ""))
        assertTrue(ResumeLogic.mayPersist(isPlayerBound = true, currentId = "t1"))
    }

    @Test
    fun guardBlocksEarlyZeroReportsUntilPastTarget() {
        assertTrue(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 0, hasEnded = false))
        assertTrue(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 29_500, hasEnded = false))
        assertFalse(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 30_500, hasEnded = false))
        assertFalse(ResumeLogic.guardBlocksSave("t1", 30_000, "other", 0, hasEnded = false))
        assertFalse(ResumeLogic.guardBlocksSave(null, 0, "t1", 0, hasEnded = false))
        assertTrue(ResumeLogic.guardSatisfied(30_000, 31_000))
        // Reaching the target satisfies the guard; below it blocks.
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
    fun nearEndPositionClearsOnSave() {
        assertTrue(ResumeLogic.shouldClearOnSave(179_500, 180_000, hasEnded = false))
        assertTrue(ResumeLogic.shouldClearOnSave(10_000, 180_000, hasEnded = true))
        assertFalse(ResumeLogic.shouldClearOnSave(100_000, 180_000, hasEnded = false))
        assertFalse(ResumeLogic.shouldClearOnSave(100_000, 0, hasEnded = false))
    }

    @Test
    fun outgoingActionSavesClearsOrSkips() {
        assertEquals(
            ResumeLogic.OutgoingAction.SAVE,
            ResumeLogic.outgoingAction(100_000, 180_000, hasEnded = false),
        )
        // Unknown duration still saves: long files report it late.
        assertEquals(
            ResumeLogic.OutgoingAction.SAVE,
            ResumeLogic.outgoingAction(100_000, 0, hasEnded = false),
        )
        // Played to the end: clear so the next tap starts at 0.
        assertEquals(
            ResumeLogic.OutgoingAction.CLEAR,
            ResumeLogic.outgoingAction(179_900, 180_000, hasEnded = true),
        )
        assertEquals(
            ResumeLogic.OutgoingAction.CLEAR,
            ResumeLogic.outgoingAction(179_500, 180_000, hasEnded = false),
        )
        // A skip restarting at 0 must not overwrite the resume point.
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(0, 180_000, hasEnded = false),
        )
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(-5, 180_000, hasEnded = false),
        )
        // Ended wins over the zero rule.
        assertEquals(
            ResumeLogic.OutgoingAction.CLEAR,
            ResumeLogic.outgoingAction(0, 180_000, hasEnded = true),
        )
    }

    @Test
    fun legacyPlaybackStateWithoutSchemaVersionDecodes() {
        val legacy = """{"positions":{"t1":12345},"lastQueueIds":["t1"],"lastCurrentId":"t1","lastPositionMs":12345}"""
        val decoded = testJson.decodeFromString(PlaybackStateData.serializer(), legacy)
        assertEquals(1, decoded.schemaVersion)
        assertEquals(12_345L, decoded.positions["t1"])
        val roundTripped = testJson.decodeFromString(
            PlaybackStateData.serializer(),
            testJson.encodeToString(PlaybackStateData.serializer(), decoded),
        )
        assertEquals(decoded, roundTripped)
    }

    @Test
    fun legacyLibraryWithoutNewFieldsDecodes() {
        val legacy = """{"schemaVersion":1,"tracks":[{"id":"t1","path":"/m/a.mp3","title":"A"}],"playlists":[],"settings":{},"positions":{"t1":9000},"lastQueueIds":[],"lastCurrentId":"","lastPositionMs":0}"""
        val decoded = testJson.decodeFromString(LibraryData.serializer(), legacy)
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
        val after = ResumeLogic.removeFromLibrary(data, "t1", nowMs = 99L)
        assertEquals(listOf("t2"), after.lastQueueIds)
        assertEquals("", after.lastCurrentId)
        assertEquals(0L, after.lastPositionMs)
        assertEquals(99L, after.playlists[0].updatedAt)
        assertEquals(1L, after.playlists[1].updatedAt)
        val afterPlaylist = ResumeLogic.removeFromPlaylist(data, "p1", "t1", nowMs = 77L)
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
        val fresh = Settings()
        assertEquals(
            ResumeLogic.PositionMode.AUTO,
            ResumeLogic.PositionMode.fromStored(fresh.playbackPositionMode, fresh.resumePlaybackOnTrackTap),
        )
        val legacy = testJson.decodeFromString<Settings>("{\"autoResume\":false}")
        assertFalse(legacy.autoResume)
        assertEquals(
            ResumeLogic.PositionMode.AUTO,
            ResumeLogic.PositionMode.fromStored(legacy.playbackPositionMode, legacy.resumePlaybackOnTrackTap),
        )
        // Legacy opt-out of resume-on-tap maps to ask.
        val legacyOptOut = testJson.decodeFromString<Settings>(
            "{\"resumePlaybackOnTrackTap\":false}",
        )
        assertEquals(
            ResumeLogic.PositionMode.ASK,
            ResumeLogic.PositionMode.fromStored(
                legacyOptOut.playbackPositionMode, legacyOptOut.resumePlaybackOnTrackTap,
            ),
        )
        assertEquals(ResumeLogic.PositionMode.OFF, ResumeLogic.PositionMode.fromStored("off", true))
        assertEquals(ResumeLogic.PositionMode.ASK, ResumeLogic.PositionMode.fromStored("ask", true))
        assertEquals(ResumeLogic.PositionMode.AUTO, ResumeLogic.PositionMode.fromStored("auto", false))
        assertEquals(ResumeLogic.PositionMode.AUTO, ResumeLogic.PositionMode.fromStored("bogus", true))
    }

    @Test
    fun landingFollowsPositionMode() {
        val off = ResumeLogic.PositionMode.OFF
        val ask = ResumeLogic.PositionMode.ASK
        val auto = ResumeLogic.PositionMode.AUTO
        assertEquals(
            ResumeLogic.Landing(ResumeLogic.LandingAction.RESTART),
            ResumeLogic.landing(45_000, 180_000, off),
        )
        assertFalse(off.recordsPositions)
        assertTrue(ask.recordsPositions)
        assertTrue(auto.recordsPositions)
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
        assertEquals(null, ResumeLogic.promptTarget(4_999, 180_000, rememberEnabled = true))
        assertEquals(5_000L, ResumeLogic.promptTarget(5_000, 180_000, rememberEnabled = true))
        assertEquals(null, ResumeLogic.promptTarget(179_500, 180_000, rememberEnabled = true))
        assertEquals(null, ResumeLogic.promptTarget(null, 180_000, rememberEnabled = true))
        assertEquals(10_000L, ResumeLogic.PROMPT_TIMEOUT_MS)
    }

    @Test
    fun recordingOffNeitherSavesClearsNorResumes() {
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(45_000, 180_000, hasEnded = false, rememberEnabled = false),
        )
        assertEquals(
            ResumeLogic.OutgoingAction.SKIP,
            ResumeLogic.outgoingAction(180_000, 180_000, hasEnded = true, rememberEnabled = false),
        )
        assertEquals(
            null,
            ResumeLogic.promptTarget(45_000, 180_000, rememberEnabled = false),
        )
        assertEquals(0L, ResumeLogic.resolveResume(45_000, 180_000, resumeEnabled = false))
    }

    @Test
    fun seventeenHourTrackPositionsAreExact() {
        // Position arithmetic is Long milliseconds end to end.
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
            ResumeLogic.outgoingAction(saved, duration, hasEnded = false),
        )
        assertFalse(ResumeLogic.shouldClearOnSave(saved, duration, hasEnded = false))
        assertEquals(0L, ResumeLogic.resolveResume(duration - 500, duration, resumeEnabled = true))
        assertTrue(ResumeLogic.guardBlocksSave("t", saved, "t", saved - 1, hasEnded = false))
        assertTrue(ResumeLogic.guardSatisfied(saved, saved))
    }

    @Test
    fun restorePrefersSavedPositionOverStaleSession() {
        // The service keeps the per-track position fresh in background.
        val savedPositionMs = 12L * 3600 * 1000
        val sessionPositionMs = 3L * 3600 * 1000
        assertEquals(savedPositionMs, ResumeLogic.restorePositionMs(savedPositionMs, sessionPositionMs, recordsPositions = true))
        assertEquals(sessionPositionMs, ResumeLogic.restorePositionMs(sessionPositionMs, savedPositionMs, recordsPositions = true))
        assertEquals(sessionPositionMs, ResumeLogic.restorePositionMs(null, sessionPositionMs, recordsPositions = true))
        assertEquals(0L, ResumeLogic.restorePositionMs(savedPositionMs, sessionPositionMs, recordsPositions = false))
        assertEquals(0L, ResumeLogic.restorePositionMs(null, -5L, recordsPositions = true))
    }

    @Test
    fun landingAutoplayEchoDoesNotDismissPrompt() {
        // The skip's autoplay echo must not answer its own prompt.
        assertFalse(ResumeLogic.playDismissesPrompt(10_000, 10_000))
        assertFalse(ResumeLogic.playDismissesPrompt(10_000, 10_999))
        assertTrue(ResumeLogic.playDismissesPrompt(10_000, 11_001))
        assertTrue(ResumeLogic.playDismissesPrompt(10_000, 14_000))
    }
}
