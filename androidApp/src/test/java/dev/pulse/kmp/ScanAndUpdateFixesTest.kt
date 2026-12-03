package dev.pulse.kmp

import dev.pulse.kmp.data.MediaPaths
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.ui.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanAndUpdateFixesTest {

    private fun track(id: String, path: String, title: String = id, favorite: Boolean = false, addedAt: Long = 10L) =
        Track(id = id, path = path, title = title, favorite = favorite, addedAt = addedAt)

    @Test
    fun autoScanRefreshesContentUriAndKeepsIdentity() {
        // A track stored before contentUri existed (empty) must gain the
        // MediaStore content URI from the fresh scan row, while id /
        // favorite / addedAt survive. Playback prefers contentUri.
        val old = track("keep", "/storage/emulated/0/Music/keep.mp3", favorite = true, addedAt = 42L)
        val fresh = old.copy(contentUri = "content://media/external/audio/media/123", favorite = false, addedAt = 99L)
        val merged = dev.pulse.kmp.data.ScanMerge.merge(
            existingTracks = listOf(old),
            existingPlaylists = emptyList(),
            found = listOf(fresh),
            successfulFolders = listOf("/"),
            now = 100L,
        )
        val t = merged.tracks.single()
        assertEquals("content://media/external/audio/media/123", t.contentUri)
        assertEquals("content://media/external/audio/media/123", t.playableUri)
        assertTrue(t.favorite)
        assertEquals(42L, t.addedAt)
        // Without a content URI the playable URI falls back to the path.
        assertEquals(old.path, old.playableUri)
    }

    @Test
    fun mediaUriEscapesSpacesAndFragments() {
        val spaced = MediaPaths.mediaUri("/storage/emulated/0/My Song.mp3")
        assertTrue(spaced.startsWith("file:///storage/emulated/0/"))
        assertTrue(spaced.contains("%20"))
        assertFalse(spaced.contains(" "))
        val hash = MediaPaths.mediaUri("/storage/emulated/0/a#b.mp3")
        assertTrue(hash.contains("%23"))
        assertFalse(hash.substringAfter("file://").contains("#"))
    }

    @Test
    fun isUnderDoesNotMatchSiblingPrefix() {
        assertTrue(MediaPaths.isUnder("/storage/emulated/0/Music/a.mp3", "/storage/emulated/0/Music"))
        assertFalse(MediaPaths.isUnder("/storage/emulated/0/MusicVideos/a.mp3", "/storage/emulated/0/Music"))
    }

    @Test
    fun rescanKeepsIdentityAddsNewFileAndDropsMissingInsideFolder() {
        val existing = listOf(
            track("old", "/music/keep.mp3", favorite = true, addedAt = 5L),
            track("gone", "/music/gone.mp3"),
            track("other", "/podcasts/stay.mp3"),
        )
        val found = listOf(
            track("fresh-keep", "/music/keep.mp3", title = "Keep"),
            track("fresh-new", "/music/new.mp3", title = "New", addedAt = 99L),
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
        assertEquals(listOf("old"), merged.playlists.first { it.name == "mine" }.trackIds)
        val music = merged.playlists.first { it.name == "music" }
        assertTrue(music.trackIds.contains("old"))
        assertTrue(music.trackIds.contains("fresh-new"))
    }

    @Test
    fun fullDeviceAutoScanPrunesMissingEverywhereAndKeepsIdentity() {
        // Auto-scan merges with successfulFolders = ["/"] (whole device):
        // tracks MediaStore no longer reports are dropped no matter
        // which folder they were in, survivors keep id/favourite/addedAt.
        val existing = listOf(
            track("keep", "/storage/emulated/0/Music/keep.mp3", favorite = true, addedAt = 5L),
            track("gone-music", "/storage/emulated/0/Music/gone.mp3"),
            track("gone-download", "/storage/emulated/0/Download/gone2.mp3"),
        )
        val found = listOf(
            track("fresh-keep", "/storage/emulated/0/Music/keep.mp3", title = "Keep"),
            track("fresh-new", "/storage/emulated/0/Download/new.mp3", title = "New", addedAt = 99L),
        )
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("keep", "gone-music"))),
            found = found,
            successfulFolders = listOf("/"),
            now = 50L,
        )
        val ids = merged.tracks.map { it.id }
        assertEquals(setOf("keep", "fresh-new"), ids.toSet())
        assertEquals(true, merged.tracks.first { it.id == "keep" }.favorite)
        assertEquals(5L, merged.tracks.first { it.id == "keep" }.addedAt)
        assertEquals(listOf("keep"), merged.playlists.first { it.name == "mine" }.trackIds)
    }

    @Test
    fun fullDeviceAutoScanWithNoFindingsWouldPruneAllSoCallerMustGuard() {
        // Documents why AppViewModel.autoScan refuses to merge an empty
        // result over a non-empty library: with root scope, "found
        // nothing" would otherwise delete every track.
        val existing = listOf(track("a", "/music/a.mp3"))
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = emptyList(),
            found = emptyList(),
            successfulFolders = listOf("/"),
            now = 1L,
        )
        assertEquals(emptyList<String>(), merged.tracks.map { it.id })
    }

    @Test
    fun failedListingDoesNotDeleteTracks() {
        val existing = listOf(track("a", "/music/a.mp3"))
        val merged = ScanMerge.merge(
            existingTracks = existing,
            existingPlaylists = emptyList(),
            found = emptyList(),
            successfulFolders = emptyList(),
            now = 1L,
        )
        assertEquals(listOf("a"), merged.tracks.map { it.id })
    }

    @Test
    fun looksLikeApkRejectsHtml() {
        assertTrue(Updater.looksLikeApk(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)))
        assertFalse(Updater.looksLikeApk("<!DOCTYPE html>".toByteArray()))
    }

    @Test
    fun redirectResolvesAgainstTheDownloadHost() {
        assertEquals(
            "https://release-assets.githubusercontent.com/apk",
            Updater.resolveRedirect(
                "https://github.com/sky1218-labs/pulse-kmp/releases/download/v1.0.2/app.apk",
                "https://release-assets.githubusercontent.com/apk",
            ),
        )
    }

    @Test
    fun selectAssetFollowsDeviceAbi() {
        val assets = listOf(
            dev.pulse.kmp.ui.ReleaseAsset("pulse-android-arm64-v8a.apk", "https://example/a", 1),
            dev.pulse.kmp.ui.ReleaseAsset("pulse-android-armeabi-v7a.apk", "https://example/b", 1),
        )
        assertEquals("pulse-android-armeabi-v7a.apk", Updater.selectAsset(assets, listOf("armeabi-v7a"))?.name)
    }
}
