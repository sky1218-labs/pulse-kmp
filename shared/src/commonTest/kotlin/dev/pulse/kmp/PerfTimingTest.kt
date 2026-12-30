package dev.pulse.kmp

import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

// Warn-only timings (docs/PERFORMANCE.md): print PERF lines for trend
// tracking, never assert on elapsed time, so a slow runner cannot flake.
class PerfTimingTest {

    private companion object {
        const val TRACK_COUNT = 3_000
    }

    private fun sampleTracks(count: Int): List<Track> = (0 until count).map { index ->
        Track(
            id = "t_$index",
            path = "/music/artist${index % 97}/album${index % 31}/track $index.mp3",
            title = "Song number $index 音樂",
            artist = "Artist ${index % 97}",
            album = "Album ${index % 31}",
            durationMs = 180_000L + index,
            fileSizeBytes = 5_000_000L + index * 137L,
            addedAt = index.toLong(),
            favorite = index % 17 == 0,
            contentUri = "content://media/external/audio/media/$index",
            fileName = "track $index.mp3",
        )
    }

    private fun reportMedianMs(label: String, block: () -> Int) {
        var result = block() // warmup
        val samples = mutableListOf<Long>()
        repeat(5) {
            val mark = TimeSource.Monotonic.markNow()
            result = block()
            samples += mark.elapsedNow().inWholeMilliseconds
        }
        samples.sort()
        println("PERF $label median_ms=${samples[2]} samples_ms=$samples result=$result")
    }

    @Test
    fun scanMerge3000() {
        val existing = sampleTracks(TRACK_COUNT)
        val found = sampleTracks(TRACK_COUNT)
        reportMedianMs("scan_merge_$TRACK_COUNT") {
            ScanMerge.merge(existing, emptyList(), found, emptyList(), nowMs = 1L).tracks.size
        }
        assertEquals(
            TRACK_COUNT,
            ScanMerge.merge(existing, emptyList(), found, emptyList(), nowMs = 1L).tracks.size,
        )
    }

    @Test
    fun trackIndexBuildAndQuery3000() {
        val all = sampleTracks(TRACK_COUNT)
        reportMedianMs("track_index_build_$TRACK_COUNT") { TrackIndex(all).visible("", false, "title", "asc").size }
        val index = TrackIndex(all)
        reportMedianMs("track_index_query_$TRACK_COUNT") {
            index.visible("song 音樂", false, "title", "asc").size
        }
        for (key in SortTracks.KEYS) {
            reportMedianMs("track_index_sort_${key}_$TRACK_COUNT") {
                TrackIndex(all).visible("", false, key, "desc").size
            }
        }
    }
}
