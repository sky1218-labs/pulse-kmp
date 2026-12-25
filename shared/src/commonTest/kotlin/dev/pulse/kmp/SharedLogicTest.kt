package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.PlaybackStateData
import dev.pulse.kmp.data.MediaPaths
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.SortTracks
import dev.pulse.kmp.data.TimeSeek
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.data.UpdatePromptPolicy
import dev.pulse.kmp.data.VersionCompare
import dev.pulse.kmp.ui.Strings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class SharedLogicTest {

    private fun tr(title: String, artist: String = "", album: String = "", durationMs: Long = 0L, addedAt: Long = 0L, path: String = "/m/x.mp3") =
        Track(id = title, path = path, title = title, artist = artist, album = album, durationMs = durationMs, addedAt = addedAt)

    @Test
    fun naturalCompareOrdersDigitRunsNumerically() {
        assertTrue(SortTracks.naturalCompare("Track 2", "Track 10") < 0)
        assertTrue(SortTracks.naturalCompare("Track 10", "Track 2") > 0)
        assertEquals(0, SortTracks.naturalCompare("Same", "Same"))
    }

    @Test
    fun sortByTitleNaturalAndReversible() {
        val tracks = listOf(tr("Track 10"), tr("Track 2"), tr("Track 1"))
        assertEquals(listOf("Track 1", "Track 2", "Track 10"), SortTracks.sort(tracks, "title", "asc").map { it.title })
        assertEquals(listOf("Track 10", "Track 2", "Track 1"), SortTracks.sort(tracks, "title", "desc").map { it.title })
    }

    @Test
    fun versionCompareSemver() {
        assertTrue(VersionCompare.compare("1.1.0", "1.0.5") > 0)
        assertTrue(VersionCompare.compare("1.0.5", "1.1.0") < 0)
        assertEquals(0, VersionCompare.compare("v1.1.0", "1.1.0"))
    }

    @Test
    fun updatePromptRespectsIgnoredVersion() {
        // Newer version prompts on automatic check.
        assertTrue(UpdatePromptPolicy.shouldPrompt("1.0.12", "1.0.11", null, interactive = false))
        // Ignored version stays silent automatically...
        assertFalse(UpdatePromptPolicy.shouldPrompt("1.0.12", "1.0.11", "1.0.12", interactive = false))
        // ...but the next version prompts again.
        assertTrue(UpdatePromptPolicy.shouldPrompt("1.0.13", "1.0.11", "1.0.12", interactive = false))
        // Manual check always shows, even for an ignored version.
        assertTrue(UpdatePromptPolicy.shouldPrompt("1.0.12", "1.0.11", "1.0.12", interactive = true))
        // Same/older/missing never prompts.
        assertFalse(UpdatePromptPolicy.shouldPrompt("1.0.11", "1.0.11", null, interactive = true))
        assertFalse(UpdatePromptPolicy.shouldPrompt("1.0.10", "1.0.11", null, interactive = false))
        assertFalse(UpdatePromptPolicy.shouldPrompt(null, "1.0.11", null, interactive = false))
    }

    @Test
    fun playlistSortByCountDesc() {
        val playlists = listOf(
            Playlist(id = "a", name = "small", trackIds = listOf("1")),
            Playlist(id = "b", name = "big", trackIds = listOf("1", "2", "3")),
        )
        assertEquals(listOf("big", "small"), PlaylistSort.sort(playlists, "count", "desc").map { it.name })
    }

    @Test
    fun timeSeekParseClampFormat() {
        assertEquals(45_000L, TimeSeek.parse("45"))
        assertEquals(90_000L, TimeSeek.parse("1:30"))
        assertEquals(3_723_000L, TimeSeek.parse("1:02:03"))
        assertEquals(3_723_000L, TimeSeek.parse("01:02:03"))
        assertEquals(null, TimeSeek.parse(""))
        assertEquals(null, TimeSeek.parse("ab"))
        assertEquals(null, TimeSeek.parse("-5"))
        assertEquals(null, TimeSeek.parse("1:60"))
        assertEquals(null, TimeSeek.parse("1:60:00"))
        assertEquals(null, TimeSeek.parse("1:2:3:4"))
        assertEquals(3_723_000L, TimeSeek.fromHms(1, 2, 3))
        assertEquals(Triple(1, 2, 3), TimeSeek.toHms(3_723_999L))
        assertEquals(60_000L, TimeSeek.clamp(90_000L, 60_000L))
        assertEquals(0L, TimeSeek.clamp(-5L, 60_000L))
        assertEquals(90_000L, TimeSeek.clamp(90_000L, 0L))
        assertTrue(TimeSeek.isValid(60_000L, 60_000L))
        assertFalse(TimeSeek.isValid(60_001L, 60_000L))
        assertTrue(TimeSeek.isValid(90_000L, 0L))
        assertEquals("01:30", TimeSeek.format(90_000L))
        assertEquals("01:02:03", TimeSeek.format(3_723_000L))
        assertEquals("00:00", TimeSeek.format(0L))
        // Ultra-long (40-50h): must not overflow/wrap at 24h.
        val fiftyHoursMs = 180_000_000L
        assertEquals(fiftyHoursMs, TimeSeek.fromHms(50, 0, 0))
        assertEquals(fiftyHoursMs, TimeSeek.parse("50:00:00"))
        assertEquals("50:00:00", TimeSeek.format(fiftyHoursMs))
        assertEquals(Triple(49, 59, 59), TimeSeek.toHms(fiftyHoursMs - 1000L))
        assertEquals(fiftyHoursMs, TimeSeek.clamp(fiftyHoursMs + 60_000L, fiftyHoursMs))
        assertTrue(TimeSeek.isValid(fiftyHoursMs, fiftyHoursMs))
        assertFalse(TimeSeek.isValid(fiftyHoursMs + 1, fiftyHoursMs))
    }

    @Test
    fun canonicalizeAndIsUnder() {
        assertEquals("/a/b.mp3", MediaPaths.canonicalize("/a//./b.mp3"))
        assertEquals("/a/b.mp3", MediaPaths.canonicalize("/a/x/../b.mp3"))
        assertTrue(MediaPaths.isUnder("/music/a.mp3", "/music"))
        assertFalse(MediaPaths.isUnder("/musicVideos/a.mp3", "/music"))
        assertTrue(MediaPaths.isUnder("/storage/emulated/0/Music/a.mp3", "/"))
        assertFalse(MediaPaths.isUnder("relative/a.mp3", "/"))
    }

    @Test
    fun mediaUriEscapesSpacesAndFragments() {
        val spaced = MediaPaths.mediaUri("/storage/emulated/0/My Song.mp3")
        assertTrue(spaced.startsWith("file:///storage/emulated/0/"))
        assertTrue(spaced.contains("%20"))
        assertFalse(spaced.contains(" "))
        val hash = MediaPaths.mediaUri("/storage/emulated/0/a#b.mp3")
        assertTrue(hash.contains("%23"))
    }

    @Test
    fun rescanMergeKeepsIdentityAndDropsMissing() {
        val existing = listOf(
            Track(id = "old", path = "/music/keep.mp3", title = "old", addedAt = 5L, favorite = true),
            Track(id = "gone", path = "/music/gone.mp3", title = "gone", addedAt = 10L),
            Track(id = "other", path = "/podcasts/stay.mp3", title = "other", addedAt = 10L),
        )
        val found = listOf(
            Track(id = "fresh-keep", path = "/music/keep.mp3", title = "Keep", addedAt = 10L),
            Track(id = "fresh-new", path = "/music/new.mp3", title = "New", addedAt = 99L),
        )
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("old", "gone"))),
            found = found,
            successfulFolders = listOf("/music"),
            now = 50L,
        )
        val ids = merged.tracks.map { it.id }
        assertTrue(ids.contains("old"))
        assertTrue(ids.contains("fresh-new"))
        assertTrue(ids.contains("other"))
        assertFalse(ids.contains("gone"))
        assertEquals(true, merged.tracks.first { it.id == "old" }.favorite)
        assertEquals(5L, merged.tracks.first { it.id == "old" }.addedAt)
    }

    @Test
    fun libraryDataJsonRoundTripKeepsShape() {
        val data = LibraryData(
            tracks = listOf(tr("Song", path = "/music/song.mp3")),
            playlists = listOf(Playlist(id = "p1", name = "mine", trackIds = listOf("Song"))),
            positions = mapOf("Song" to 12345L),
        )
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val text = json.encodeToString(LibraryData.serializer(), data)
        val back = json.decodeFromString(LibraryData.serializer(), text)
        assertEquals(data, back)
        assertTrue(text.contains("\"tracks\""))
        assertTrue(text.contains("\"playlists\""))
        assertTrue(text.contains("\"positions\""))
    }

    @Test
    fun libraryDataDecodesFileWithoutSchemaVersion() {
        val text = """{"tracks":[],"playlists":[],"settings":{},"positions":{"a":7},"lastQueueIds":["a"],"lastCurrentId":"a","lastPositionMs":42}"""
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val back = json.decodeFromString(LibraryData.serializer(), text)
        assertEquals(1, back.schemaVersion)
        assertEquals(7L, back.positions["a"])
        assertEquals("a", back.lastCurrentId)
        assertEquals(42L, back.lastPositionMs)
    }

    @Test
    fun playbackStateJsonRoundTrip() {
        val state = PlaybackStateData(
            positions = mapOf("x" to 99L),
            lastQueueIds = listOf("x", "y"),
            lastCurrentId = "y",
            lastPositionMs = 1234L,
        )
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val back = json.decodeFromString(
            PlaybackStateData.serializer(),
            json.encodeToString(PlaybackStateData.serializer(), state),
        )
        assertEquals(state, back)
    }

    @Test
    fun stringsSubstitutePlaceholdersInOrder() {
        assertEquals("3 首", Strings.t("zh-TW", "songsAdded", 3).replace("已加入 ", "").replace(" 首", " 首"))
        assertTrue(Strings.t("en", "songsAdded", 2).contains("2"))
        assertEquals("Pulse", Strings.t("en", "appName"))
    }
}
