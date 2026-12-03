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
        // The 1.0.1 wipe: pending placeholder (player not bound) saved 0.
        assertFalse(ResumeLogic.mayPersist(playerBound = false, currentId = "t1"))
        assertFalse(ResumeLogic.mayPersist(playerBound = true, currentId = ""))
        assertTrue(ResumeLogic.mayPersist(playerBound = true, currentId = "t1"))
    }

    @Test
    fun guardBlocksEarlyZeroReportsUntilPastTarget() {
        // Seek/restore to 30s: reports of 0 / 29s are blocked, 31s+ passes.
        assertTrue(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 0, ended = false))
        assertTrue(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 29_500, ended = false))
        assertFalse(ResumeLogic.guardBlocksSave("t1", 30_000, "t1", 30_500, ended = false))
        assertFalse(ResumeLogic.guardBlocksSave("t1", 30_000, "other", 0, ended = false))
        assertFalse(ResumeLogic.guardBlocksSave(null, 0, "t1", 0, ended = false))
        assertTrue(ResumeLogic.guardSatisfied(30_000, 31_000))
        assertFalse(ResumeLogic.guardSatisfied(30_000, 30_500))
    }

    @Test
    fun resumeUsesSavedPositionWithoutThresholds() {
        // Short tracks and early positions resume (Flutter rule).
        assertEquals(3_000L, ResumeLogic.resolveResume(3_000, 8_000, resumeEnabled = true))
        assertEquals(2_000L, ResumeLogic.resolveResume(2_000, 180_000, resumeEnabled = true))
        // Unknown duration (0) still resumes; the player clamps.
        assertEquals(45_000L, ResumeLogic.resolveResume(45_000, 0, resumeEnabled = true))
        // Near-end / finished restarts; disabled or missing starts at 0.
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
    fun oldPlaybackStateWithoutSchemaVersionDecodes() {
        // 1.0.1 files have no schemaVersion field (migration test).
        val legacy = """{"positions":{"t1":12345},"lastQueueIds":["t1"],"lastCurrentId":"t1","lastPositionMs":12345}"""
        val decoded = json.decodeFromString(PlaybackStateData.serializer(), legacy)
        assertEquals(1, decoded.schemaVersion)
        assertEquals(12_345L, decoded.positions["t1"])
        // Round-trip keeps the new field (additive-only).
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
}
