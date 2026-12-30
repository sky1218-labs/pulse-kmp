package dev.pulse.kmp

import androidx.media3.common.PlaybackException
import dev.pulse.kmp.data.MediaPaths
import dev.pulse.kmp.data.PlaybackErrorLogic
import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.ScanMerge
import dev.pulse.kmp.data.Scanner
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.ui.ReleaseAsset
import dev.pulse.kmp.ui.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanAndUpdaterTest {

    private fun track(id: String, path: String, title: String = id, favorite: Boolean = false, addedAt: Long = 10L) =
        Track(id = id, path = path, title = title, favorite = favorite, addedAt = addedAt)

    private fun mergeScan(
        existingTracks: List<Track>,
        found: List<Track>,
        existingPlaylists: List<Playlist> = emptyList(),
        successfulFolders: List<String> = emptyList(),
        nowMs: Long,
    ) = ScanMerge.merge(
        existingTracks = existingTracks,
        existingPlaylists = existingPlaylists,
        found = found,
        successfulFolders = successfulFolders,
        nowMs = nowMs,
    )

    @Test
    fun autoScanRefreshesContentUriAndKeepsIdentity() {
        val old = track("keep", "/storage/emulated/0/Music/keep.mp3", favorite = true, addedAt = 42L)
        val fresh = old.copy(contentUri = "content://media/external/audio/media/123", favorite = false, addedAt = 99L)
        val merged = mergeScan(existingTracks = listOf(old), found = listOf(fresh), nowMs = 100L)
        val mergedTrack = merged.tracks.single()
        assertEquals("content://media/external/audio/media/123", mergedTrack.contentUri)
        assertEquals("content://media/external/audio/media/123", mergedTrack.playableUri)
        assertTrue(mergedTrack.favorite)
        assertEquals(42L, mergedTrack.addedAt)
        assertEquals(old.path, old.playableUri)
    }

    @Test
    fun mediaUriEscapesSpacesAndFragments() {
        val spacedUri = MediaPaths.mediaUri("/storage/emulated/0/My Song.mp3")
        assertTrue(spacedUri.startsWith("file:///storage/emulated/0/"))
        assertTrue(spacedUri.contains("%20"))
        assertFalse(spacedUri.contains(" "))
        val hashUri = MediaPaths.mediaUri("/storage/emulated/0/a#b.mp3")
        assertTrue(hashUri.contains("%23"))
        assertFalse(hashUri.substringAfter("file://").contains("#"))
        // A literal %20 in the file name must encode to %2520, not decode to a space.
        val percentUri = MediaPaths.mediaUri("/storage/emulated/0/a%20b.mp3")
        assertTrue(percentUri.contains("a%2520b.mp3"))
    }

    @Test
    fun mediaPathIsUnderRejectsSiblingPrefix() {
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
        val merged = mergeScan(
            existingTracks = existing,
            found = found,
            existingPlaylists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("old", "gone"))),
            successfulFolders = listOf("/music"),
            nowMs = 50L,
        )
        val ids = merged.tracks.map { it.id }
        assertTrue(ids.contains("old"))
        assertTrue(ids.contains("fresh-new"))
        assertTrue(ids.contains("other"))
        assertFalse(ids.contains("gone"))
        assertTrue(merged.tracks.first { it.id == "old" }.favorite)
        assertEquals(5L, merged.tracks.first { it.id == "old" }.addedAt)
        assertEquals(listOf("old"), merged.playlists.first { it.name == "mine" }.trackIds)
        val folderPlaylist = merged.playlists.first { it.name == "music" }
        assertTrue(folderPlaylist.trackIds.contains("old"))
        assertTrue(folderPlaylist.trackIds.contains("fresh-new"))
    }

    @Test
    fun partialAutoScanKeepsMissingTracksFavoritesAndPlaylists() {
        // No folder was successfully listed, so missing tracks must be kept.
        val existing = listOf(
            track("keep", "/storage/emulated/0/Music/keep.mp3", favorite = true, addedAt = 5L),
            track("missing-music", "/storage/emulated/0/Music/gone.mp3", favorite = true),
            track("missing-download", "/storage/emulated/0/Download/gone2.mp3"),
        )
        val found = listOf(
            track("fresh-keep", "/storage/emulated/0/Music/keep.mp3", title = "Keep"),
            track("fresh-new", "/storage/emulated/0/Download/new.mp3", title = "New", addedAt = 99L),
        )
        val merged = mergeScan(
            existingTracks = existing,
            found = found,
            existingPlaylists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("keep", "missing-music"))),
            nowMs = 50L,
        )
        val ids = merged.tracks.map { it.id }
        assertEquals(setOf("keep", "missing-music", "missing-download", "fresh-new"), ids.toSet())
        assertTrue(merged.tracks.first { it.id == "keep" }.favorite)
        assertTrue(merged.tracks.first { it.id == "missing-music" }.favorite)
        assertEquals(5L, merged.tracks.first { it.id == "keep" }.addedAt)
        assertEquals(listOf("keep", "missing-music"), merged.playlists.first { it.name == "mine" }.trackIds)
    }

    @Test
    fun autoScanWithNoFindingsKeepsWholeLibrary() {
        val existing = listOf(track("a", "/music/a.mp3", favorite = true))
        val merged = mergeScan(
            existingTracks = existing,
            found = emptyList(),
            existingPlaylists = listOf(Playlist(id = "p", name = "mine", trackIds = listOf("a"))),
            nowMs = 1L,
        )
        assertEquals(listOf("a"), merged.tracks.map { it.id })
        assertEquals(listOf("a"), merged.playlists.first { it.name == "mine" }.trackIds)
    }

    @Test
    fun emptyScanResultKeepsExistingTracks() {
        val existing = listOf(track("a", "/music/a.mp3"))
        val merged = mergeScan(existingTracks = existing, found = emptyList(), nowMs = 1L)
        assertEquals(listOf("a"), merged.tracks.map { it.id })
    }

    @Test
    fun scanSelectionFiltersPendingTrashedAndKeepsAudiobooks() {
        val modernSelection = Scanner.selectionForSdk(34)
        assertTrue(modernSelection.contains("is_pending = 0"))
        assertTrue(modernSelection.contains("is_trashed = 0"))
        assertTrue(modernSelection.contains("is_music"))
        assertTrue(modernSelection.contains("is_podcast"))
        assertTrue(modernSelection.contains("%.m4b"))
        // These columns do not exist before API 30 and must not be named.
        val legacySelection = Scanner.selectionForSdk(29)
        assertFalse(legacySelection.contains("is_pending"))
        assertFalse(legacySelection.contains("is_trashed"))
    }

    @Test
    fun scanExtensionsIncludeLongFormFormats() {
        assertTrue(Scanner.isAudioExtension("/music/book.m4b"))
        assertTrue(Scanner.isAudioExtension("/music/book.MP4"))
        assertTrue(Scanner.isAudioExtension("/music/voice.amr"))
        assertTrue(Scanner.isAudioExtension("/music/song.flac"))
        assertFalse(Scanner.isAudioExtension("/music/cover.jpg"))
        assertFalse(Scanner.isAudioExtension("/music/noext"))
    }

    @Test
    fun volumeRootOfDerivesStorageRoots() {
        assertEquals(
            "/storage/1234-ABCD",
            Scanner.volumeRootOf("/storage/1234-ABCD/Android/data/dev.pulse.kmp/files"),
        )
        assertEquals(
            "/storage/emulated/0",
            Scanner.volumeRootOf("/storage/emulated/0/Android/data/dev.pulse.kmp/files"),
        )
        assertNull(Scanner.volumeRootOf("/storage/emulated/0/Music"))
    }

    @Test
    fun playbackErrorCodesMatchMedia3() {
        assertEquals(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackErrorLogic.IO_FILE_NOT_FOUND,
        )
        assertEquals(
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackErrorLogic.IO_NO_PERMISSION,
        )
        assertEquals(
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackErrorLogic.IO_READ_POSITION_OUT_OF_RANGE,
        )
    }

    @Test
    fun looksLikeApkAcceptsZipHeaderAndRejectsHtml() {
        assertTrue(Updater.looksLikeApk(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)))
        assertFalse(Updater.looksLikeApk("<!DOCTYPE html>".toByteArray()))
    }

    @Test
    fun redirectResolutionKeepsAbsoluteAssetUrl() {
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
            ReleaseAsset("pulse-android-arm64-v8a.apk", "https://example/a", 1),
            ReleaseAsset("pulse-android-armeabi-v7a.apk", "https://example/b", 1),
        )
        assertEquals("pulse-android-armeabi-v7a.apk", Updater.selectAsset(assets, listOf("armeabi-v7a"))?.name)
    }
}
