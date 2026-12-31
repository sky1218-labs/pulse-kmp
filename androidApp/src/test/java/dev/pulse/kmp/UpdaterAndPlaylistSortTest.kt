package dev.pulse.kmp

import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.VersionCompare
import dev.pulse.kmp.ui.ReleaseAsset
import dev.pulse.kmp.ui.UpdateChecker
import dev.pulse.kmp.ui.Updater
import dev.pulse.kmp.ui.mergePlaylistTrackIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterAndPlaylistSortTest {

    private fun asset(name: String) = ReleaseAsset(name, "https://example.com/$name", 1000L)

    @Test
    fun selectAssetPrefersReleaseArm64Apk() {
        val assets = listOf(
            asset("pulse-android-release.aab"),
            asset("pulse-android-armeabi-v7a.apk"),
            asset("pulse-android-arm64-v8a.apk"),
        )
        assertEquals("pulse-android-arm64-v8a.apk", Updater.selectAsset(assets)?.name)
    }

    @Test
    fun selectAssetSkipsDebugBuilds() {
        val assets = listOf(
            asset("pulse-android-arm64-v8a-debug.apk"),
            asset("pulse-android-armeabi-v7a.apk"),
        )
        assertEquals("pulse-android-armeabi-v7a.apk", Updater.selectAsset(assets)?.name)
    }

    @Test
    fun selectAssetReturnsNullWhenNoApk() {
        assertNull(Updater.selectAsset(listOf(asset("pulse-android-release.aab"))))
    }

    @Test
    fun downloadSourcesPutDirectUrlBeforeMirrors() {
        val url = "https://github.com/sky1218-labs/pulse-kmp/releases/download/v1.0.15/pulse-android-arm64-v8a.apk"
        assertEquals(
            listOf(url, "https://gh-proxy.com/$url", "https://ghfast.top/$url"),
            Updater.downloadSources(url, expectedSha256 = "abc123"),
        )
    }

    @Test
    fun downloadSourcesSkipMirrorsWithoutDigest() {
        val url = "https://github.com/sky1218-labs/pulse-kmp/releases/download/v1.0.15/pulse-android-arm64-v8a.apk"
        assertEquals(listOf(url), Updater.downloadSources(url, expectedSha256 = null))
        assertEquals(listOf(url), Updater.downloadSources(url, expectedSha256 = ""))
        assertEquals(listOf(url), Updater.downloadSources(url, expectedSha256 = "  "))
    }

    @Test
    fun selectAssetIsCaseInsensitive() {
        val assets = listOf(
            asset("PULSE-ANDROID-ARMEABI-V7A.APK"),
            asset("Pulse-Android-ARM64-V8A.Apk"),
            asset("pulse-android-arm64-v8a-DEBUG.apk"),
        )
        assertEquals("Pulse-Android-ARM64-V8A.Apk", Updater.selectAsset(assets)?.name)
    }

    @Test
    fun selectAssetFallbackAcceptsUniversalOnly() {
        val universal = listOf(
            asset("pulse-android-x86_64.apk"),
            asset("pulse-android-universal.apk"),
        )
        assertEquals(
            "pulse-android-universal.apk",
            Updater.selectAsset(universal, listOf("arm64-v8a"))?.name,
        )
        // Another ABI alone is not a fallback, and neither is a plain APK
        // with no universal marker.
        assertNull(Updater.selectAsset(listOf(asset("pulse-android-x86_64.apk")), listOf("arm64-v8a")))
        assertNull(Updater.selectAsset(listOf(asset("pulse-android.apk")), listOf("arm64-v8a")))
        assertNull(
            Updater.selectAsset(
                listOf(asset("pulse-android-universal-arm64-v8a.apk")),
                listOf("armeabi-v7a"),
            ),
        )
    }

    @Test
    fun archiveMatchesInstalledRequiresPackageNewerVersionAndSameCertificate() {
        val certificate = setOf("aa11")
        assertTrue(
            Updater.archiveMatchesInstalled(
                "dev.pulse.kmp", "dev.pulse.kmp", 28L, 27L, certificate, certificate,
            ),
        )
        assertFalse(
            Updater.archiveMatchesInstalled(
                "dev.other.app", "dev.pulse.kmp", 28L, 27L, certificate, certificate,
            ),
        )
        assertFalse(
            Updater.archiveMatchesInstalled(
                "dev.pulse.kmp", "dev.pulse.kmp", 27L, 27L, certificate, certificate,
            ),
        )
        assertFalse(
            Updater.archiveMatchesInstalled(
                "dev.pulse.kmp", "dev.pulse.kmp", 26L, 27L, certificate, certificate,
            ),
        )
        assertFalse(
            Updater.archiveMatchesInstalled(
                "dev.pulse.kmp", "dev.pulse.kmp", 28L, 27L, setOf("bb22"), certificate,
            ),
        )
        assertFalse(
            Updater.archiveMatchesInstalled(
                "dev.pulse.kmp", "dev.pulse.kmp", 28L, 27L, emptySet(), certificate,
            ),
        )
        assertFalse(
            Updater.archiveMatchesInstalled(
                null, "dev.pulse.kmp", 28L, 27L, certificate, certificate,
            ),
        )
    }

    @Test
    fun existingTargetValidRequiresDigestMatch() {
        assertTrue(Updater.existingTargetValid(100L, 100L, sha256Matches = true))
        assertFalse(Updater.existingTargetValid(100L, 100L, sha256Matches = null))
        assertFalse(Updater.existingTargetValid(100L, 0L, sha256Matches = true))
        assertFalse(Updater.existingTargetValid(100L, 100L, sha256Matches = false))
    }

    @Test
    fun updateCheckCacheIsNotFreshAfterClockMovesBackwards() {
        val nowMs = 1_000_000_000L
        assertTrue(UpdateChecker.isCacheFresh(nowMs - 60_000L, nowMs))
        assertFalse(UpdateChecker.isCacheFresh(nowMs + 60_000L, nowMs))
        assertFalse(UpdateChecker.isCacheFresh(0L, nowMs))
        assertFalse(UpdateChecker.isCacheFresh(nowMs - 7 * 60 * 60 * 1000L, nowMs))
    }

    @Test
    fun mergePlaylistTrackIdsKeepsStaleIdsInRelativeSlots() {
        val resolved = setOf("a", "b", "c")
        assertEquals(
            listOf("c", "stale", "a", "b"),
            mergePlaylistTrackIds(
                persistedIds = listOf("a", "stale", "b", "c"),
                reorderedResolvedIds = listOf("c", "a", "b"),
                resolvedIds = resolved,
            ),
        )
        // No reorder: stale ids survive a plain write-back untouched.
        assertEquals(
            listOf("a", "stale", "b"),
            mergePlaylistTrackIds(listOf("a", "stale", "b"), listOf("a", "b"), resolved),
        )
        // A resolved id dropped from the reorder stays dropped; stale stays
        // in its slot while surviving resolved ids fill the resolved slots.
        assertEquals(
            listOf("b", "stale"),
            mergePlaylistTrackIds(listOf("a", "stale", "b"), listOf("b"), resolved),
        )
        // Newly added resolved ids append after the persisted slots.
        assertEquals(
            listOf("a", "stale", "c"),
            mergePlaylistTrackIds(listOf("a", "stale"), listOf("a", "c"), resolved),
        )
    }

    @Test
    fun parseReleaseReadsTagAndAssets() {
        val body = """
            {"tag_name":"v1.0.0","assets":[
              {"name":"pulse-android-arm64-v8a.apk","size":13744542,
               "browser_download_url":"https://github.com/x/releases/download/v1.0.0/pulse-android-arm64-v8a.apk"},
              {"name":"pulse-android-release.aab","size":13450956,
               "browser_download_url":"https://github.com/x/releases/download/v1.0.0/pulse-android-release.aab"}
            ]}
        """.trimIndent()
        val parsed = Updater.parseRelease(body)
        assertEquals("1.0.0", parsed?.first)
        assertEquals(2, parsed?.second?.size)
        assertEquals(13744542L, parsed?.second?.first()?.sizeBytes)
        assertEquals(
            "pulse-android-arm64-v8a.apk",
            Updater.selectAsset(parsed!!.second)?.name,
        )
    }

    @Test
    fun parseReleaseReadsNotesAndDigest() {
        val body = """
            {"tag_name":"v1.0.2","body":"Fixes and polish.","assets":[
              {"name":"pulse-android-arm64-v8a.apk","size":100,
               "digest":"sha256:ABCDEF0123",
               "browser_download_url":"https://example.com/a.apk"}
            ]}
        """.trimIndent()
        assertEquals("Fixes and polish.", Updater.parseReleaseNotes(body))
        assertEquals("ABCDEF0123", Updater.parseRelease(body)?.second?.first()?.sha256)
        assertEquals("", Updater.parseReleaseNotes("not json"))
    }

    @Test
    fun versionCompareHandlesShortAndEqualVersions() {
        assertEquals(0, VersionCompare.compare("1.0.2", "1.0.2"))
        assertEquals(0, VersionCompare.compare("v1.0.2", "1.0.2"))
        assertTrue(VersionCompare.compare("1.0.2", "1.0.1") > 0)
        assertTrue(VersionCompare.compare("1.0.1", "1.0.2") < 0)
        assertTrue(VersionCompare.compare("1.1", "1.0.9") > 0)
        assertEquals(0, VersionCompare.compare("1.0", "1.0.0"))
    }

    @Test
    fun hintVersionNeverReportsUpdateWithoutNewerRelease() {
        assertNull(UpdateChecker.hintVersion(UpdateChecker.CURRENT_VERSION, null))
        assertNull(UpdateChecker.hintVersion(null, null))
        assertNull(UpdateChecker.hintVersion("0.0.1", null))
    }

    @Test
    fun parseReleaseRejectsGarbage() {
        assertNull(Updater.parseRelease("not json"))
        assertNull(Updater.parseRelease("{}"))
    }

    private fun playlist(name: String, createdAt: Long, updatedAt: Long, trackCount: Int) =
        Playlist(id = name, name = name, trackIds = List(trackCount) { "t$it" }, createdAt = createdAt, updatedAt = updatedAt)

    @Test
    fun playlistSortSupportsRecentNameCreatedAndCount() {
        val playlists = listOf(
            playlist("Beta", createdAt = 100, updatedAt = 300, trackCount = 2),
            playlist("alpha", createdAt = 300, updatedAt = 100, trackCount = 5),
            playlist("Gamma", createdAt = 200, updatedAt = 200, trackCount = 1),
        )
        assertEquals(listOf("Beta", "Gamma", "alpha"), PlaylistSort.sort(playlists, "recent", "desc").map { it.name })
        assertEquals(listOf("alpha", "Beta", "Gamma"), PlaylistSort.sort(playlists, "name", "asc").map { it.name })
        assertEquals(listOf("alpha", "Gamma", "Beta"), PlaylistSort.sort(playlists, "created", "desc").map { it.name })
        assertEquals(listOf("alpha", "Beta", "Gamma"), PlaylistSort.sort(playlists, "count", "desc").map { it.name })
        assertEquals(listOf("Gamma", "Beta", "alpha"), PlaylistSort.sort(playlists, "count", "asc").map { it.name })
    }
}
