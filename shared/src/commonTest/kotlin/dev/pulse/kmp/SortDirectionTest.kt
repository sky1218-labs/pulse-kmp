package dev.pulse.kmp

import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Direction coverage for the v1.0.8 sort dialogs: every key must
 * honour asc/desc, and desc must be the exact reverse of asc so the
 * 升序/降序 toggle in the dialog always flips the visible order.
 */
class SortDirectionTest {

    private fun tr(title: String, artist: String = "", album: String = "", durationMs: Long = 0L, addedAt: Long = 0L, path: String = "/m/$title.mp3") =
        Track(id = title, path = path, title = title, artist = artist, album = album, durationMs = durationMs, addedAt = addedAt)

    @Test
    fun everyTrackKeyReversesWithDirection() {
        val tracks = listOf(
            tr("b", artist = "y", album = "m", durationMs = 300, addedAt = 30),
            tr("a", artist = "x", album = "n", durationMs = 100, addedAt = 10),
            tr("c", artist = "z", album = "l", durationMs = 200, addedAt = 20),
        )
        for (key in SortTracks.KEYS) {
            val asc = SortTracks.sort(tracks, key, "asc")
            val desc = SortTracks.sort(tracks, key, "desc")
            assertEquals(asc.reversed(), desc, "key=$key")
        }
        // Spot-check concrete orders, not just the reverse invariant.
        assertEquals(listOf("a", "b", "c"), SortTracks.sort(tracks, "title", "asc").map { it.title })
        assertEquals(listOf("c", "b", "a"), SortTracks.sort(tracks, "title", "desc").map { it.title })
        assertEquals(listOf("a", "c", "b"), SortTracks.sort(tracks, "duration", "asc").map { it.title })
        assertEquals(listOf("b", "c", "a"), SortTracks.sort(tracks, "dateAdded", "desc").map { it.title })
    }

    @Test
    fun everyPlaylistKeyReversesWithDirection() {
        val playlists = listOf(
            Playlist(id = "1", name = "beta", trackIds = listOf("a"), createdAt = 20, updatedAt = 30),
            Playlist(id = "2", name = "alpha", trackIds = listOf("a", "b", "c"), createdAt = 10, updatedAt = 10),
            Playlist(id = "3", name = "gamma", trackIds = listOf("a", "b"), createdAt = 30, updatedAt = 20),
        )
        for (key in PlaylistSort.KEYS) {
            val asc = PlaylistSort.sort(playlists, key, "asc")
            val desc = PlaylistSort.sort(playlists, key, "desc")
            assertEquals(asc.reversed(), desc, "key=$key")
        }
        assertEquals(listOf("alpha", "beta", "gamma"), PlaylistSort.sort(playlists, "name", "asc").map { it.name })
        assertEquals(listOf("gamma", "beta", "alpha"), PlaylistSort.sort(playlists, "name", "desc").map { it.name })
        assertEquals(listOf("alpha", "gamma", "beta"), PlaylistSort.sort(playlists, "count", "desc").map { it.name })
        assertEquals(listOf("beta", "gamma", "alpha"), PlaylistSort.sort(playlists, "count", "asc").map { it.name })
    }

    @Test
    fun defaultDirectionsUnchanged() {
        assertEquals("desc", SortTracks.defaultDir("dateAdded"))
        assertEquals("asc", SortTracks.defaultDir("title"))
        assertEquals("asc", PlaylistSort.defaultDir("name"))
        assertEquals("desc", PlaylistSort.defaultDir("recent"))
    }
}
