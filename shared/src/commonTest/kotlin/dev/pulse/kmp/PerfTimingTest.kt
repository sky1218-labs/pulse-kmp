package dev.pulse.kmp

import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.TrackIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

/**
 * Warn-only performance timings for the shared-logic hot paths
 * (docs/PERFORMANCE.md, DECISIONS (at)/(au)). These print PERF lines
 * for trend tracking in CI logs; they never assert on elapsed time,
 * so a slow runner cannot flake a release. Correctness of the timed
 * operations is asserted by the dedicated tests.
 */
class PerfTimingTest {

    private fun tracks(n: Int): List<Track> = (0 until n).map { i ->
        Track(
            id = "t_$i",
            path = "/music/artist${i % 97}/album${i % 31}/track $i.mp3",
            title = "Song number $i 音樂",
            artist = "Artist ${i % 97}",
            album = "Album ${i % 31}",
            durationMs = 180_000L + i,
            fileSizeBytes = 5_000_000L + i * 137L,
            addedAt = i.toLong(),
            favorite = i % 17 == 0,
            contentUri = "content://media/external/audio/media/$i",
            fileName = "track $i.mp3",
        )
    }

    private fun medianMs(label: String, block: () -> Int) {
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
        val existing = tracks(3_000)
        val found = tracks(3_000)
        medianMs("scan_merge_3000") {
            ScanMerge.merge(existing, emptyList(), found, emptyList(), now = 1L).tracks.size
        }
        assertEquals(
            3_000,
            ScanMerge.merge(existing, emptyList(), found, emptyList(), now = 1L).tracks.size,
        )
    }

    @Test
    fun trackIndexBuildAndQuery3000() {
        val all = tracks(3_000)
        medianMs("track_index_build_3000") { TrackIndex(all).visible("", false, "title", "asc").size }
        val index = TrackIndex(all)
        medianMs("track_index_query_3000") {
            index.visible("song 音樂", false, "title", "asc").size
        }
        for (key in SortTracks.KEYS) {
            medianMs("track_index_sort_${key}_3000") {
                TrackIndex(all).visible("", false, key, "desc").size
            }
        }
    }
}
