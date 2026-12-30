package dev.pulse.kmp

import dev.pulse.kmp.data.Favorites
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FavoritesTest {

    @Test
    fun toggleFlipsOnlyTheTargetTrack() {
        val tracks = listOf(testTrack("a"), testTrack("b", favorite = true), testTrack("c"))
        val result = Favorites.toggle(tracks, "a")
        assertTrue(result.first { it.id == "a" }.favorite)
        assertTrue(result.first { it.id == "b" }.favorite)
        assertFalse(result.first { it.id == "c" }.favorite)
    }

    @Test
    fun toggleTwiceRestoresOriginal() {
        val tracks = listOf(testTrack("a", favorite = true))
        val result = Favorites.toggle(Favorites.toggle(tracks, "a"), "a")
        assertTrue(result.first().favorite)
    }

    @Test
    fun toggleUnknownIdIsNoOp() {
        val tracks = listOf(testTrack("a"))
        assertEquals(tracks, Favorites.toggle(tracks, "missing"))
    }

    @Test
    fun favoriteTracksFiltersAndKeepsLibraryOrder() {
        val tracks = listOf(
            testTrack("a", favorite = true),
            testTrack("b"),
            testTrack("c", favorite = true),
            testTrack("d"),
        )
        assertEquals(listOf("a", "c"), Favorites.favoriteTracks(tracks).map { it.id })
    }

    @Test
    fun favoriteTracksIsEmptyWhenNoneFlagged() {
        assertEquals(emptyList(), Favorites.favoriteTracks(listOf(testTrack("a"), testTrack("b"))))
    }

    @Test
    fun unfavoriteRemovesFromFavoritesList() {
        val tracks = listOf(testTrack("a", favorite = true), testTrack("b", favorite = true))
        val result = Favorites.toggle(tracks, "a")
        assertEquals(listOf("b"), Favorites.favoriteTracks(result).map { it.id })
    }
}
