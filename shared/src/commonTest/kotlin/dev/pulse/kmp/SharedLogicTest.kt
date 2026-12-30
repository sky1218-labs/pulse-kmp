package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.PlaybackStateData
import dev.pulse.kmp.data.MediaPaths
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.SleepRemaining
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

    private fun tr(title: String, artist: String = "", album: String = "", durationMs: Long = 0L, addedAt: Long = 0L, path: String = "/m/$title.mp3") =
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
        // 17h file (field report): display/seek round-trip is exact.
        assertEquals(61_200_000L, TimeSeek.parse("17:00:00"))
        assertEquals("17:00:00", TimeSeek.format(61_200_000L))
        assertEquals("12:34:56", TimeSeek.format(45_296_000L))
        assertEquals(45_296_000L, TimeSeek.parse(TimeSeek.format(45_296_000L)))
        // Scrub slider carries milliseconds as Float: at 17h the
        // Float step is 4ms, so drag target/display/seek agree to
        // well under a second; the coarse part is pixels (about a
        // minute per pixel on a phone-width bar), shown live while
        // dragging so the user sees the exact target time.
        val scrubTarget = 45_296_000L
        assertTrue(kotlin.math.abs(scrubTarget.toFloat().toLong() - scrubTarget) <= 4L)
        val fraction = scrubTarget.toFloat() / 61_200_000f
        assertTrue(kotlin.math.abs((fraction * 61_200_000f).toLong() - scrubTarget) <= 8L)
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

    @Test
    fun versionCompareBuildMetadataPrereleaseAndOverflow() {
        assertTrue(VersionCompare.compare("1.0.13+build", "1.0.12") > 0)
        assertEquals(0, VersionCompare.compare("1.0.13+build.5", "1.0.13"))
        assertTrue(VersionCompare.compare("1.0.0-beta", "1.0.0") < 0)
        assertTrue(VersionCompare.compare("1.0.0-1", "1.0.0") < 0)
        assertTrue(VersionCompare.compare("1.0.0-alpha", "1.0.0-alpha.1") < 0)
        assertTrue(VersionCompare.compare("1.0.0-alpha.1", "1.0.0-alpha.beta") < 0)
        assertEquals(0, VersionCompare.compare("V1.2.0", "1.2.0"))
        assertTrue(
            VersionCompare.compare("99999999999999999999.0.0", "2.0.0") > 0,
        )
        assertEquals(0, VersionCompare.compare("1.0", "1.0.0"))
    }

    @Test
    fun timeSeekOverflowIsNullAndSleepCeils() {
        assertEquals(null, TimeSeek.parse("9999999999999999:00:00"))
        assertEquals(null, TimeSeek.parse("9999999999999999999"))
        assertEquals(null, TimeSeek.parse("+5"))
        assertEquals(Int.MAX_VALUE.toLong() * 3600L * 1000L, TimeSeek.fromHms(Int.MAX_VALUE, 0, 0))
        assertEquals("00:01", SleepRemaining.format(10_500L, 10_000L))
        assertEquals("01:00", SleepRemaining.format(69_900L, 10_000L))
        assertEquals(null, SleepRemaining.format(10_000L, 10_000L))
    }

    @Test
    fun isUnderEmptyFolderMatchesNothing() {
        assertFalse(MediaPaths.isUnder("/music/a.mp3", ""))
        assertTrue(MediaPaths.isUnder("/music/a.mp3", "/"))
    }

    @Test
    fun rescanPreservesMetadataAndContentUriWhenFoundBlank() {
        val existing = listOf(
            Track(
                id = "keep", path = "/music/keep.mp3", title = "Keep", artist = "A",
                album = "Al", durationMs = 1000L, fileSizeBytes = 10L, addedAt = 5L,
                favorite = true, contentUri = "content://x/1",
            ),
        )
        val found = listOf(
            Track(id = "fresh", path = "/music/keep.mp3", title = "", addedAt = 99L),
        )
        val merged = ScanMerge.merge(existing, emptyList(), found, emptyList(), now = 50L)
        val track = merged.tracks.single()
        assertEquals("keep", track.id)
        assertEquals("Keep", track.title)
        assertEquals("A", track.artist)
        assertEquals(1000L, track.durationMs)
        assertEquals("content://x/1", track.contentUri)
        assertTrue(track.favorite)
    }

    @Test
    fun movedFileMatchesByContentUriNotDuplicate() {
        val existing = listOf(
            Track(
                id = "keep", path = "/music/old.mp3", title = "Keep", addedAt = 5L,
                favorite = true, contentUri = "content://x/1",
            ),
        )
        val found = listOf(
            Track(
                id = "fresh", path = "/download/new.mp3", title = "Keep",
                addedAt = 99L, contentUri = "content://x/1",
            ),
        )
        val merged = ScanMerge.merge(
            existing,
            listOf(Playlist(id = "p", name = "mine", trackIds = listOf("keep"))),
            found, emptyList(), now = 50L,
        )
        assertEquals(1, merged.tracks.size)
        assertEquals("keep", merged.tracks[0].id)
        assertEquals("/download/new.mp3", merged.tracks[0].path)
        assertTrue(merged.tracks[0].favorite)
        assertEquals(listOf("keep"), merged.playlists.first { it.name == "mine" }.trackIds)
    }

    @Test
    fun duplicateExistingRowsFoldAndRemapPlaylistRefs() {
        val existing = listOf(
            Track(id = "a", path = "/music/x.mp3", title = "X"),
            Track(id = "b", path = "/music/x.mp3", title = "X dup"),
            Track(id = "a", path = "/music/y.mp3", title = "Y"),
        )
        val merged = ScanMerge.merge(
            existing,
            listOf(Playlist(id = "p", name = "mine", trackIds = listOf("b", "a"))),
            emptyList(), emptyList(), now = 50L,
        )
        assertEquals(2, merged.tracks.size)
        assertEquals(merged.tracks.map { it.id }.distinct().size, 2)
        val mine = merged.playlists.first { it.name == "mine" }
        assertEquals(listOf("a"), mine.trackIds)
    }

    @Test
    fun folderPlaylistsMarkerTombstoneAndDeparted() {
        val tracks = listOf(
            Track(id = "a", path = "/music/a.mp3", title = "A"),
            Track(id = "b", path = "/other/music/b.mp3", title = "B"),
            Track(id = "c", path = "/podcasts/c.mp3", title = "C"),
        )
        val user = Playlist(id = "u", name = "music", trackIds = listOf("c"))
        val merged = ScanMerge.merge(
            tracks, listOf(user), tracks, emptyList(), now = 50L,
        )
        // User playlist untouched; two marked folder playlists (same leaf).
        assertEquals(listOf("c"), merged.playlists.first { it.id == "u" }.trackIds)
        assertEquals("", merged.playlists.first { it.id == "u" }.folderPath)
        val marked = merged.playlists.filter { it.folderPath.isNotBlank() }
        assertEquals(setOf("/music", "/other/music", "/podcasts"), marked.map { it.folderPath }.toSet())
        // Deleted folder playlist is not recreated.
        val afterDelete = ScanMerge.merge(
            tracks, listOf(user), tracks, emptyList(), now = 60L,
            deletedFolderPaths = listOf("/music"),
        )
        assertFalse(afterDelete.playlists.any { it.folderPath == "/music" })
        // Departed track leaves its folder playlist.
        val moved = listOf(
            Track(id = "a", path = "/podcasts/a.mp3", title = "A"),
            Track(id = "b", path = "/other/music/b.mp3", title = "B"),
        )
        val afterMove = ScanMerge.merge(
            merged.tracks, merged.playlists, moved, emptyList(), now = 70L,
        )
        assertEquals(
            emptyList(),
            afterMove.playlists.first { it.folderPath == "/music" }.trackIds,
        )
    }
}
