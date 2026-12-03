package dev.pulse.kmp

import dev.pulse.kmp.data.Favorites
import dev.pulse.kmp.data.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FavoritesTest {

    private fun track(id: String, favorite: Boolean = false) =
        Track(id = id, path = "/music/$id.mp3", title = id, favorite = favorite)

    @Test
    fun toggleFlipsOnlyTheTargetTrack() {
        val tracks = listOf(track("a"), track("b", favorite = true), track("c"))
        val out = Favorites.toggle(tracks, "a")
        assertTrue(out.first { it.id == "a" }.favorite)
        assertTrue(out.first { it.id == "b" }.favorite)
        assertFalse(out.first { it.id == "c" }.favorite)
    }

    @Test
    fun toggleTwiceRestoresOriginal() {
        val tracks = listOf(track("a", favorite = true))
        val out = Favorites.toggle(Favorites.toggle(tracks, "a"), "a")
        assertTrue(out.first().favorite)
    }

    @Test
    fun toggleUnknownIdIsNoOp() {
        val tracks = listOf(track("a"))
        assertEquals(tracks, Favorites.toggle(tracks, "missing"))
    }

    @Test
    fun favoriteTracksFiltersAndKeepsLibraryOrder() {
        val tracks = listOf(
            track("a", favorite = true),
            track("b"),
            track("c", favorite = true),
            track("d"),
        )
        assertEquals(listOf("a", "c"), Favorites.favoriteTracks(tracks).map { it.id })
    }

    @Test
    fun favoriteTracksEmptyWhenNoneFlagged() {
        assertEquals(emptyList(), Favorites.favoriteTracks(listOf(track("a"), track("b"))))
    }

    @Test
    fun unfavoriteRemovesFromFavoritesList() {
        val tracks = listOf(track("a", favorite = true), track("b", favorite = true))
        val out = Favorites.toggle(tracks, "a")
        assertEquals(listOf("b"), Favorites.favoriteTracks(out).map { it.id })
    }
}
