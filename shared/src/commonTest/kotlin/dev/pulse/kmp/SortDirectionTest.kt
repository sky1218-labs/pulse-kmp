package dev.pulse.kmp

import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.SortTracks
import kotlin.test.Test
import kotlin.test.assertEquals

class SortDirectionTest {

    @Test
    fun everyTrackKeyReversesWithDirection() {
        val tracks = listOf(
            trackByTitle("b", artist = "y", album = "m", durationMs = 300, addedAt = 30),
            trackByTitle("a", artist = "x", album = "n", durationMs = 100, addedAt = 10),
            trackByTitle("c", artist = "z", album = "l", durationMs = 200, addedAt = 20),
        )
        for (key in SortTracks.KEYS) {
            val ascending = SortTracks.sort(tracks, key, "asc")
            val descending = SortTracks.sort(tracks, key, "desc")
            assertEquals(ascending.reversed(), descending, "key=$key")
        }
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
            val ascending = PlaylistSort.sort(playlists, key, "asc")
            val descending = PlaylistSort.sort(playlists, key, "desc")
            assertEquals(ascending.reversed(), descending, "key=$key")
        }
        assertEquals(listOf("alpha", "beta", "gamma"), PlaylistSort.sort(playlists, "name", "asc").map { it.name })
        assertEquals(listOf("gamma", "beta", "alpha"), PlaylistSort.sort(playlists, "name", "desc").map { it.name })
        assertEquals(listOf("alpha", "gamma", "beta"), PlaylistSort.sort(playlists, "count", "desc").map { it.name })
        assertEquals(listOf("beta", "gamma", "alpha"), PlaylistSort.sort(playlists, "count", "asc").map { it.name })
    }

    @Test
    fun defaultSortDirectionsAreFixed() {
        assertEquals("desc", SortTracks.defaultDirection("dateAdded"))
        assertEquals("asc", SortTracks.defaultDirection("title"))
        assertEquals("asc", PlaylistSort.defaultDirection("name"))
        assertEquals("desc", PlaylistSort.defaultDirection("recent"))
    }
}
