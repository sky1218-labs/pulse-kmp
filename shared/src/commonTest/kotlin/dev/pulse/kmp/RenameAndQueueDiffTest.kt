package dev.pulse.kmp

import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.QueueDiff
import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RenameAndQueueDiffTest {

    @Test
    fun displayTitleFollowsCurrentFileNameNotStaleTag() {
        val renamed = Track(
            id = "a", path = "/Download/new-name.mp3", title = "old-name",
            fileName = "new-name.mp3",
        )
        assertEquals("new-name", renamed.displayTitle)
        // Legacy rows have no fileName; the path stem still wins.
        val legacy = Track(id = "b", path = "/Download/renamed.mp3", title = "old-name")
        assertEquals("renamed", legacy.displayTitle)
        assertEquals("a.b.c", Track.fileNameStem("a.b.c.mp3"))
        assertEquals(".hidden", Track.fileNameStem(".hidden"))
    }

    @Test
    fun rescanAfterRenameSameContentUriShowsNewName() {
        val existing = listOf(
            Track(
                id = "keep", path = "/Download/old-name.mp3", title = "old-name",
                fileName = "old-name.mp3", favorite = true, addedAt = 5L,
                contentUri = "content://media/external/audio/media/7",
            ),
        )
        // MediaStore TITLE can stay stale after an external rename.
        val found = listOf(
            Track(
                id = "fresh", path = "/Download/new-name.mp3", title = "old-name",
                fileName = "new-name.mp3", addedAt = 99L,
                contentUri = "content://media/external/audio/media/7",
            ),
        )
        val merged = ScanMerge.merge(
            existing,
            listOf(Playlist(id = "p", name = "mine", trackIds = listOf("keep"))),
            found, emptyList(), nowMs = 50L,
        )
        val track = merged.tracks.single()
        assertEquals("keep", track.id)
        assertEquals("new-name", track.displayTitle)
        assertEquals("new-name", track.title)
        assertTrue(track.favorite)
        assertEquals(listOf("keep"), merged.playlists.first { it.id == "p" }.trackIds)
    }

    @Test
    fun rescanAfterRenameWithNewMediaStoreRowMergesIdentity() {
        val existing = listOf(
            Track(
                id = "keep", path = "/Download/old-name.mp3", title = "old-name",
                fileName = "old-name.mp3", durationMs = 3_600_000L,
                fileSizeBytes = 52_000_000L, favorite = true, addedAt = 5L,
                contentUri = "content://media/external/audio/media/7",
            ),
        )
        val found = listOf(
            Track(
                id = "fresh", path = "/Music/new-name.mp3", title = "new-name",
                fileName = "new-name.mp3", durationMs = 3_600_000L,
                fileSizeBytes = 52_000_000L, addedAt = 99L,
                contentUri = "content://media/external/audio/media/42",
            ),
        )
        val merged = ScanMerge.merge(existing, emptyList(), found, emptyList(), nowMs = 50L)
        val track = merged.tracks.single()
        assertEquals("keep", track.id)
        assertEquals("/Music/new-name.mp3", track.path)
        assertEquals("new-name", track.displayTitle)
        assertTrue(track.favorite)
        assertEquals(5L, track.addedAt)
    }

    @Test
    fun differentSongWithSameSizeAndDurationIsNotMerged() {
        val existing = listOf(
            Track(
                id = "old", path = "/music/one.mp3", title = "One", artist = "A",
                durationMs = 1000L, fileSizeBytes = 2000L, favorite = true,
            ),
        )
        val found = listOf(
            Track(
                id = "fresh", path = "/music/two.mp3", title = "Two", artist = "B",
                durationMs = 1000L, fileSizeBytes = 2000L,
            ),
        )
        val merged = ScanMerge.merge(existing, emptyList(), found, emptyList(), nowMs = 50L)
        assertEquals(setOf("old", "fresh"), merged.tracks.map { it.id }.toSet())
    }

    @Test
    fun ambiguousRenameCandidatesAreNotMerged() {
        fun existingTrack(id: String, name: String) = Track(
            id = id, path = "/music/$name.mp3", title = name, fileName = "$name.mp3",
            durationMs = 1000L, fileSizeBytes = 2000L,
        )
        val existing = listOf(existingTrack("a", "alpha"), existingTrack("b", "beta"))
        val found = listOf(
            Track(
                id = "fresh", path = "/music/gamma.mp3", title = "gamma",
                fileName = "gamma.mp3", durationMs = 1000L, fileSizeBytes = 2000L,
            ),
        )
        val merged = ScanMerge.merge(existing, emptyList(), found, emptyList(), nowMs = 50L)
        assertEquals(setOf("a", "b", "fresh"), merged.tracks.map { it.id }.toSet())
    }

    private data class QueueItem(val id: String, val title: String = id)

    private fun applyQueueOps(old: List<QueueItem>, ops: List<QueueDiff.Op<QueueItem>>): List<QueueItem> {
        val working = old.toMutableList()
        for (op in ops) {
            when (op) {
                is QueueDiff.Op.Remove -> working.removeAt(op.index)
                is QueueDiff.Op.Insert<*> -> working.add(op.index, op.item as QueueItem)
                is QueueDiff.Op.Move -> working.add(op.toIndex, working.removeAt(op.fromIndex))
                is QueueDiff.Op.Replace<*> -> working[op.index] = op.item as QueueItem
            }
        }
        return working
    }

    @Test
    fun deletingNonCurrentTrackIsASingleRemoveOp() {
        val old = listOf(QueueItem("a"), QueueItem("b"), QueueItem("c"))
        val new = listOf(QueueItem("a"), QueueItem("c"))
        val ops = QueueDiff.diff(old, new) { it.id }
        assertEquals(listOf<QueueDiff.Op<QueueItem>>(QueueDiff.Op.Remove(1)), ops)
        assertEquals(new, applyQueueOps(old, ops))
    }

    @Test
    fun renameIsASingleReplaceOpAndNoChangeIsEmpty() {
        val old = listOf(QueueItem("a"), QueueItem("b", "old-name"))
        val new = listOf(QueueItem("a"), QueueItem("b", "new-name"))
        val ops = QueueDiff.diff(old, new) { it.id }
        assertEquals(
            listOf<QueueDiff.Op<QueueItem>>(QueueDiff.Op.Replace(1, QueueItem("b", "new-name"))),
            ops,
        )
        assertEquals(emptyList(), QueueDiff.diff(old, old) { it.id })
    }

    @Test
    fun largeRescanMergeKeepsEveryTrackAndFolderPlaylist() {
        // Library scale: 3000 tracks, half renamed, plus duplicate rows.
        val existing = (0 until 3000).map { i ->
            Track(
                id = "t$i", path = "/Music/f${i % 30}/song$i.mp3",
                title = "song$i", fileName = "song$i.mp3",
                durationMs = 1000L + i, fileSizeBytes = 5000L + i,
                favorite = i % 7 == 0, addedAt = i.toLong(),
                contentUri = "content://media/$i",
            )
        }
        val foundBeforeDuplicates = existing.mapIndexed { i, old ->
            if (i % 2 == 0) {
                old.copy(
                    id = "fresh$i", path = "/Music/f${i % 30}/renamed$i.mp3",
                    fileName = "renamed$i.mp3", contentUri = "content://media/new$i",
                )
            } else {
                old.copy(id = "fresh$i")
            }
        }
        val found = foundBeforeDuplicates + foundBeforeDuplicates.subList(2000, 2100)
        val merged = ScanMerge.merge(
            existing, emptyList(), found,
            (0 until 30).map { "/Music/f$it" }, nowMs = 50L,
        )
        assertEquals(3000, merged.tracks.size)
        assertEquals(3000, merged.tracks.map { it.id }.toSet().size)
        val renamedTrack = merged.tracks.first { it.path.endsWith("renamedTrack.mp3") }
        assertEquals("t0", renamedTrack.id)
        assertTrue(renamedTrack.favorite)
        val folderPlaylists = merged.playlists.filter { it.folderPath.isNotBlank() }
        assertEquals(30, folderPlaylists.size)
        assertEquals(3000, folderPlaylists.sumOf { it.trackIds.size })
    }

    @Test
    fun diffTransformsArbitraryQueuesExactly() {
        val cases = listOf(
            listOf("a", "b", "c", "d") to listOf("d", "a", "x", "c"),
            listOf("a", "b", "c") to emptyList(),
            emptyList<String>() to listOf("a", "b"),
            listOf("a", "b", "c", "d", "e") to listOf("e", "d", "c", "b", "a"),
            listOf("a", "a", "b") to listOf("b", "a"),
        )
        for ((oldIds, newIds) in cases) {
            val old = oldIds.map { QueueItem(it) }
            val new = newIds.map { QueueItem(it) }
            assertEquals(new, applyQueueOps(old, QueueDiff.diff(old, new) { it.id }))
        }
    }
}
