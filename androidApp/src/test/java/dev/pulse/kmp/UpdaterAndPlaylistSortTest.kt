package dev.pulse.kmp

import dev.pulse.kmp.data.Playlist
import dev.pulse.kmp.data.PlaylistSort
import dev.pulse.kmp.data.VersionCompare
import dev.pulse.kmp.ui.UpdateChecker
import dev.pulse.kmp.ui.ReleaseAsset
import dev.pulse.kmp.ui.Updater
import org.junit.Assert.assertEquals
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
    fun selectAssetNullWhenNoApk() {
        assertNull(Updater.selectAsset(listOf(asset("pulse-android-release.aab"))))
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
        // End to end: the parsed payload selects the arm64 APK.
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
    fun versionCompareEdges() {
        // Equal versions (the single-release case after cleanup) are
        // NOT an update; patch bumps are; v-prefixes are ignored.
        assertEquals(0, VersionCompare.compare("1.0.2", "1.0.2"))
        assertEquals(0, VersionCompare.compare("v1.0.2", "1.0.2"))
        assertTrue(VersionCompare.compare("1.0.2", "1.0.1") > 0)
        assertTrue(VersionCompare.compare("1.0.1", "1.0.2") < 0)
        assertTrue(VersionCompare.compare("1.1", "1.0.9") > 0)
        assertEquals(0, VersionCompare.compare("1.0", "1.0.0"))
    }

    @Test
    fun hintVersionSingleReleaseNoFalseUpdate() {
        // After release cleanup only the latest release exists; when it
        // equals the installed version there must be no hint.
        assertNull(UpdateChecker.hintVersion(UpdateChecker.CURRENT_VERSION, null))
        assertNull(UpdateChecker.hintVersion(null, null))
        assertNull(UpdateChecker.hintVersion("0.0.1", null))
    }

    @Test
    fun parseReleaseRejectsGarbage() {
        assertNull(Updater.parseRelease("not json"))
        assertNull(Updater.parseRelease("{}"))
    }

    private fun pl(name: String, created: Long, updated: Long, count: Int) =
        Playlist(id = name, name = name, trackIds = List(count) { "t$it" }, createdAt = created, updatedAt = updated)

    @Test
    fun playlistSortRecentNameCreatedCount() {
        val lists = listOf(
            pl("Beta", created = 100, updated = 300, count = 2),
            pl("alpha", created = 300, updated = 100, count = 5),
            pl("Gamma", created = 200, updated = 200, count = 1),
        )
        assertEquals(listOf("Beta", "Gamma", "alpha"), PlaylistSort.sort(lists, "recent", "desc").map { it.name })
        assertEquals(listOf("alpha", "Beta", "Gamma"), PlaylistSort.sort(lists, "name", "asc").map { it.name })
        assertEquals(listOf("alpha", "Gamma", "Beta"), PlaylistSort.sort(lists, "created", "desc").map { it.name })
        assertEquals(listOf("alpha", "Beta", "Gamma"), PlaylistSort.sort(lists, "count", "desc").map { it.name })
        assertEquals(listOf("Gamma", "Beta", "alpha"), PlaylistSort.sort(lists, "count", "asc").map { it.name })
    }
}
