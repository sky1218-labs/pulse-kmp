package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.PlaybackErrorLogic
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.ScanMerge
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Rescan reconciliation (DECISIONS (bb)): only mounted volumes are
// authoritative; unmounted volumes and failed scans delete nothing.
class ScanReconciliationTest {

    @Test
    fun externalDeleteThenRescanRemovesTrackAndReferences() {
        val existing = listOf(
            testTrack("keep", "/storage/emulated/0/Music/keep.mp3", favorite = true, addedAt = 5L),
            testTrack("gone", "/storage/emulated/0/Download/gone.mp3", favorite = true, addedAt = 5L),
        )
        val found = listOf(testTrack("fresh-keep", "/storage/emulated/0/Music/keep.mp3", addedAt = 5L))
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = listOf(
                Playlist(id = "p", name = "mine", trackIds = listOf("keep", "gone")),
            ),
            found = found,
            successfulFolders = listOf("/storage/emulated/0"),
            nowMs = 50L,
        )
        assertEquals(listOf("keep"), merged.tracks.map { it.id })
        assertEquals(setOf("gone"), merged.removedIds)
        assertEquals(listOf("keep"), merged.playlists.first { it.name == "mine" }.trackIds)

        val data = LibraryData(
            tracks = existing,
            positions = mapOf("keep" to 1000L, "gone" to 2000L, "orphan" to 3000L),
            lastQueueIds = listOf("gone", "keep"),
            lastCurrentId = "gone",
            lastPositionMs = 2000L,
        )
        val pruned = ResumeLogic.pruneOrphans(data, merged.tracks.map { it.id }.toSet())
        assertEquals(mapOf("keep" to 1000L), pruned.positions)
        assertEquals(listOf("keep"), pruned.lastQueueIds)
        assertEquals("", pruned.lastCurrentId)
        assertEquals(0L, pruned.lastPositionMs)
    }

    @Test
    fun allDeletedEmptyScanClearsLibrary() {
        val existing = listOf(testTrack("a", "/storage/emulated/0/Music/a.mp3", addedAt = 5L))
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("a"))),
            found = emptyList(),
            successfulFolders = listOf("/storage/emulated/0"),
            nowMs = 50L,
        )
        assertTrue(merged.tracks.isEmpty())
        assertEquals(setOf("a"), merged.removedIds)
        assertTrue(merged.playlists.first { it.name == "mine" }.trackIds.isEmpty())
    }

    @Test
    fun unmountedVolumeTracksSurviveRescan() {
        val existing = listOf(
            testTrack("phone", "/storage/emulated/0/Music/a.mp3", addedAt = 5L),
            testTrack("sd", "/storage/1234-ABCD/Music/b.mp3", favorite = true, addedAt = 5L),
        )
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = emptyList(),
            found = listOf(testTrack("fresh", "/storage/emulated/0/Music/a.mp3", addedAt = 5L)),
            successfulFolders = listOf("/storage/emulated/0"),
            nowMs = 50L,
        )
        assertEquals(setOf("phone", "sd"), merged.tracks.map { it.id }.toSet())
        assertTrue(merged.removedIds.isEmpty())
    }

    @Test
    fun failedScanMergeDeletesNothing() {
        // A failed scan passes no authoritative folders.
        val existing = listOf(testTrack("a", "/storage/emulated/0/Music/a.mp3", favorite = true, addedAt = 5L))
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = emptyList(),
            found = emptyList(),
            successfulFolders = emptyList(),
            nowMs = 50L,
        )
        assertEquals(listOf("a"), merged.tracks.map { it.id })
        assertTrue(merged.removedIds.isEmpty())
    }

    @Test
    fun pruneOrphansFollowsDuplicateRemap() {
        val data = LibraryData(
            positions = mapOf("dup" to 5000L, "keep" to 1000L),
            lastQueueIds = listOf("dup", "keep", "dup"),
            lastCurrentId = "dup",
            lastPositionMs = 5000L,
        )
        val pruned = ResumeLogic.pruneOrphans(
            data,
            liveIds = setOf("keep"),
            idRemap = mapOf("dup" to "keep"),
        )
        assertEquals(mapOf("keep" to 5000L), pruned.positions)
        assertEquals(listOf("keep"), pruned.lastQueueIds)
        assertEquals("keep", pruned.lastCurrentId)
        assertEquals(5000L, pruned.lastPositionMs)
    }

    @Test
    fun playbackErrorActionDependsOnErrorKind() {
        assertEquals(
            PlaybackErrorLogic.Action.REMOVE_AND_ADVANCE,
            PlaybackErrorLogic.actionFor(PlaybackErrorLogic.IO_FILE_NOT_FOUND),
        )
        assertEquals(
            PlaybackErrorLogic.Action.SKIP,
            PlaybackErrorLogic.actionFor(PlaybackErrorLogic.IO_NO_PERMISSION),
        )
        assertEquals(
            PlaybackErrorLogic.Action.SKIP,
            PlaybackErrorLogic.actionFor(PlaybackErrorLogic.IO_READ_POSITION_OUT_OF_RANGE),
        )
        // Other errors stay visible instead of burning through the queue.
        assertEquals(PlaybackErrorLogic.Action.STAY, PlaybackErrorLogic.actionFor(4005))
        assertFalse(PlaybackErrorLogic.actionFor(2000) == PlaybackErrorLogic.Action.REMOVE_AND_ADVANCE)
    }
}
