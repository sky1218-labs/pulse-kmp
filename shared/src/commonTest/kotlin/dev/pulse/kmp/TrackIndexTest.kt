package dev.pulse.kmp

import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackIndex
import dev.pulse.kmp.data.TrackSearch
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackIndexTest {

    private val tracks = listOf(
        Track(id = "1", path = "/Music/Track 10.mp3", title = "Track 10", artist = "音樂家", album = "A", durationMs = 300, addedAt = 30, fileName = "Track 10.mp3"),
        Track(id = "2", path = "/Music/Track 2.mp3", title = "Track 2", artist = "音乐家", album = "A", durationMs = 200, addedAt = 20, favorite = true, fileName = "Track 2.mp3"),
        Track(id = "3", path = "/Music/track 02.mp3", title = "track 02", artist = "Bob", album = "B", durationMs = 200, addedAt = 20, fileName = "track 02.mp3"),
        Track(id = "4", path = "/Podcast/ep1.mp3", title = "Hello World", artist = "Alice", album = "", durationMs = 100, addedAt = 40, favorite = true, fileName = "ep1.mp3"),
        Track(id = "5", path = "/Podcast/ep2.mp3", title = "Hello", artist = "World Band", album = "Live", durationMs = 100, addedAt = 10, fileName = "ep2.mp3"),
    )

    @Test
    fun indexMatchesFilterThenSortForEveryKeyAndQuery() {
        val index = TrackIndex(tracks)
        val queries = listOf("", "track", "音樂", "音乐", "hello world", "alice hello", "nomatch")
        for (key in SortTracks.KEYS) {
            for (dir in listOf("asc", "desc")) {
                for (query in queries) {
                    for (favOnly in listOf(false, true)) {
                        val base = if (favOnly) tracks.filter { it.favorite } else tracks
                        val expected = SortTracks.sort(TrackSearch.filter(base, query), key, dir)
                        assertEquals(
                            expected.map { it.id },
                            index.visible(query, favOnly, key, dir).map { it.id },
                            "key=$key dir=$dir query=$query favOnly=$favOnly",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun keywordCannotMatchAcrossFieldBoundary() {
        // "helloworld" spans title/artist of track 5 only if fields were
        // concatenated without a separator; it must not match.
        val index = TrackIndex(tracks)
        assertEquals(emptyList(), index.visible("helloworld", false, "title", "asc"))
        assertEquals(
            TrackSearch.filter(tracks, "helloworld").map { it.id },
            index.visible("helloworld", false, "title", "asc").map { it.id },
        )
    }
}
