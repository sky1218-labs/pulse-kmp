package dev.pulse.kmp

import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.VersionCompare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SortTracksAndVersionCompareTest {

    private fun track(title: String, artist: String = "", album: String = "", durationMs: Long = 0L, addedAt: Long = 0L, path: String = "/m/$title.mp3") =
        Track(id = title, path = path, title = title, artist = artist, album = album, durationMs = durationMs, addedAt = addedAt)

    @Test
    fun naturalCompareOrdersDigitRunsNumerically() {
        assertTrue(SortTracks.naturalCompare("Track 2", "Track 10") < 0)
        assertTrue(SortTracks.naturalCompare("Track 10", "Track 2") > 0)
        assertEquals(0, SortTracks.naturalCompare("Same", "Same"))
    }

    @Test
    fun sortByTitleIsNaturalAndReversible() {
        val tracks = listOf(track("Track 10"), track("Track 2"), track("Track 1"))
        assertEquals(listOf("Track 1", "Track 2", "Track 10"), SortTracks.sort(tracks, "title", "asc").map { it.title })
        assertEquals(listOf("Track 10", "Track 2", "Track 1"), SortTracks.sort(tracks, "title", "desc").map { it.title })
    }

    @Test
    fun sortByDateAddedTreatsMissingAsOldest() {
        val tracks = listOf(track("new", addedAt = 300), track("unstamped"), track("old", addedAt = 100))
        assertEquals(listOf("new", "old", "unstamped"), SortTracks.sort(tracks, "dateAdded", "desc").map { it.title })
    }

    @Test
    fun sortByArtistFallsThroughToAlbumThenTitle() {
        val tracks = listOf(
            track("one", artist = "B", album = "Z"),
            track("two", artist = "B", album = "A"),
            track("three", artist = "A", album = "Z"),
        )
        assertEquals(listOf("three", "two", "one"), SortTracks.sort(tracks, "artist", "asc").map { it.title })
    }

    @Test
    fun versionCompareOrdersVersionsAndIgnoresLeadingV() {
        assertTrue(VersionCompare.compare("1.0.0", "0.3.0") > 0)
        assertTrue(VersionCompare.compare("0.2.4", "0.3.0") < 0)
        assertEquals(0, VersionCompare.compare("v1.0.0", "1.0.0"))
    }
}
