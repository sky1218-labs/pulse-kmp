package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.LibraryNormalize
import dev.pulse.kmp.data.PlaybackErrorLogic
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** v1.0.24 audit fixes: load normalization, sort stability, guards. */
class LibraryNormalizeTest {

    private fun track(
        id: String,
        path: String,
        title: String = id,
        artist: String = "",
        album: String = "",
        addedAt: Long = 0L,
        favorite: Boolean = false,
    ) = Track(
        id = id, path = path, title = title, artist = artist, album = album,
        addedAt = addedAt, favorite = favorite,
    )

    @Test
    fun duplicateTrackRowsFoldKeepingFavoriteAndEarliestAddedAt() {
        val data = LibraryData(
            tracks = listOf(
                track("a", "/m/song.mp3", addedAt = 500L),
                track("dup", "/m/song.mp3", addedAt = 100L, favorite = true),
                track("b", "/m/other.mp3"),
            ),
            playlists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("dup", "a", "b", "b"))),
            positions = mapOf("dup" to 9000L, "a" to 3000L),
            lastQueueIds = listOf("dup", "b"),
            lastCurrentId = "dup",
        )
        val normalized = LibraryNormalize.normalize(data)
        assertEquals(listOf("a", "b"), normalized.tracks.map { it.id })
        val folded = normalized.tracks.first()
        assertTrue(folded.favorite)
        assertEquals(100L, folded.addedAt)
        assertEquals(listOf("a", "b"), normalized.playlists.single().trackIds)
        assertEquals(9000L, normalized.positions["a"])
        assertEquals(listOf("a", "b"), normalized.lastQueueIds)
        assertEquals("a", normalized.lastCurrentId)
    }

    @Test
    fun sameIdDifferentPathKeepsBothUnderUniqueIds() {
        val data = LibraryData(
            tracks = listOf(
                track("a", "/m/one.mp3"),
                track("a", "/m/two.mp3"),
            ),
        )
        val normalized = LibraryNormalize.normalize(data)
        assertEquals(2, normalized.tracks.size)
        assertEquals(2, normalized.tracks.map { it.id }.toSet().size)
    }

    @Test
    fun duplicatePlaylistsMergeTrackIds() {
        val data = LibraryData(
            playlists = listOf(
                Playlist(id = "p", name = "mine", trackIds = listOf("a"), createdAt = 50L, updatedAt = 60L),
                Playlist(id = "p", name = "mine", trackIds = listOf("b", "a"), createdAt = 10L, updatedAt = 90L),
            ),
        )
        val playlist = LibraryNormalize.normalize(data).playlists.single()
        assertEquals(listOf("a", "b"), playlist.trackIds)
        assertEquals(10L, playlist.createdAt)
        assertEquals(90L, playlist.updatedAt)
    }

    @Test
    fun unknownArtistAlbumNormalizeToBlank() {
        assertEquals("", LibraryNormalize.normalizeMetadata("<unknown>"))
        assertEquals("", LibraryNormalize.normalizeMetadata(" <UNKNOWN> "))
        assertEquals("Someone", LibraryNormalize.normalizeMetadata("Someone"))
        val data = LibraryData(
            tracks = listOf(track("a", "/m/a.mp3", artist = "<unknown>", album = "<unknown>")),
        )
        val normalized = LibraryNormalize.normalize(data).tracks.single()
        assertEquals("", normalized.artist)
        assertEquals("", normalized.album)
    }

    @Test
    fun cleanupOnlyDeletesGoneRowsUnderMountedRoots() {
        val tracks = listOf(
            track("gone-internal", "/storage/emulated/0/Music/a.mp3"),
            track("gone-sd", "/storage/1234-ABCD/Music/b.mp3"),
            track("alive", "/storage/emulated/0/Music/c.mp3"),
        )
        val gone = setOf("gone-internal", "gone-sd")
        assertEquals(
            setOf("gone-internal"),
            LibraryNormalize.deletableMissing(tracks, gone, listOf("/storage/emulated/0")),
        )
        assertEquals(
            emptySet(),
            LibraryNormalize.deletableMissing(tracks, gone, emptyList()),
        )
    }

    @Test
    fun sortTiesBreakByPathAndDescReversesComparator() {
        val tracks = listOf(
            track("2", "/m/b/same.mp3", title = "Same"),
            track("1", "/m/a/same.mp3", title = "Same"),
            track("3", "/m/c/same.mp3", title = "Same"),
        )
        val asc = SortTracks.sort(tracks, "title", "asc")
        assertEquals(listOf("1", "2", "3"), asc.map { it.id })
        // Input order must not matter, and desc is the exact reverse.
        val shuffled = SortTracks.sort(tracks.reversed(), "title", "asc")
        assertEquals(asc.map { it.id }, shuffled.map { it.id })
        assertEquals(asc.reversed().map { it.id }, SortTracks.sort(tracks, "title", "desc").map { it.id })
        // TrackIndex mirrors the same order.
        val index = TrackIndex(tracks)
        assertEquals(asc.map { it.id }, index.visible("", false, "title", "asc").map { it.id })
        assertEquals(
            asc.reversed().map { it.id },
            index.visible("", false, "title", "desc").map { it.id },
        )
    }

    @Test
    fun playlistSortTiesBreakById() {
        val playlists = listOf(
            Playlist(id = "b", name = "same"),
            Playlist(id = "a", name = "same"),
        )
        assertEquals(listOf("a", "b"), PlaylistSort.sort(playlists, "name", "asc").map { it.id })
        assertEquals(listOf("b", "a"), PlaylistSort.sort(playlists, "name", "desc").map { it.id })
    }

    @Test
    fun resumptionPrefersSavedPositionAndNearEndRestarts() {
        assertEquals(
            50_000L,
            ResumeLogic.resumptionPositionMs(50_000L, 10_000L, 60_000L, records = true),
        )
        assertEquals(
            0L,
            ResumeLogic.resumptionPositionMs(59_500L, 10_000L, 60_000L, records = true),
        )
        assertEquals(
            10_000L,
            ResumeLogic.resumptionPositionMs(null, 10_000L, 60_000L, records = true),
        )
        assertEquals(
            0L,
            ResumeLogic.resumptionPositionMs(50_000L, 10_000L, 60_000L, records = false),
        )
    }

    @Test
    fun remapPositionKeepsLarger() {
        assertEquals(9000L, ResumeLogic.remapPositionValue(9000L, 3000L))
        assertEquals(9000L, ResumeLogic.remapPositionValue(3000L, 9000L))
        assertEquals(3000L, ResumeLogic.remapPositionValue(null, 3000L))
        assertNull(ResumeLogic.remapPositionValue(null, null))
        assertNull(ResumeLogic.remapPositionValue(0L, null))
    }

    @Test
    fun missingFileActionVerifiesBeforeDeleting() {
        assertEquals(
            PlaybackErrorLogic.MissingFileAction.REPAIR_URI_AND_RETRY,
            PlaybackErrorLogic.missingFileAction(PlaybackErrorLogic.FileState.EXISTS, true),
        )
        assertEquals(
            PlaybackErrorLogic.MissingFileAction.SKIP,
            PlaybackErrorLogic.missingFileAction(PlaybackErrorLogic.FileState.UNKNOWN, true),
        )
        assertEquals(
            PlaybackErrorLogic.MissingFileAction.SKIP,
            PlaybackErrorLogic.missingFileAction(PlaybackErrorLogic.FileState.GONE, false),
        )
        assertEquals(
            PlaybackErrorLogic.MissingFileAction.REMOVE_AND_ADVANCE,
            PlaybackErrorLogic.missingFileAction(PlaybackErrorLogic.FileState.GONE, true),
        )
    }
}
