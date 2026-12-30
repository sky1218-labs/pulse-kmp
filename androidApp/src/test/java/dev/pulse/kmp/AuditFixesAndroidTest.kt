package dev.pulse.kmp

import dev.pulse.kmp.data.LibraryData
import dev.pulse.kmp.data.LibraryRepository
import dev.pulse.kmp.data.Scanner
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.ui.Updater
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.24 audit fixes on the Android side: guards and integrity. */
class AuditFixesAndroidTest {

    @Test
    fun zeroByteFileIsUnknownNotGone() {
        assertEquals(
            Scanner.Reachability.UNKNOWN,
            Scanner.reachabilityForFile(isFile = true, length = 0L, exists = true, hasContentUri = false),
        )
        assertEquals(
            Scanner.Reachability.REACHABLE,
            Scanner.reachabilityForFile(isFile = true, length = 10L, exists = true, hasContentUri = false),
        )
        assertEquals(
            Scanner.Reachability.GONE,
            Scanner.reachabilityForFile(isFile = false, length = 0L, exists = false, hasContentUri = false),
        )
        assertEquals(null, Scanner.reachabilityForFile(false, 0L, exists = false, hasContentUri = true))
        assertEquals(Scanner.Reachability.UNKNOWN, Scanner.reachabilityForUriSize(0L))
        assertEquals(Scanner.Reachability.UNKNOWN, Scanner.reachabilityForUriSize(null))
        assertEquals(Scanner.Reachability.REACHABLE, Scanner.reachabilityForUriSize(10L))
    }

    @Test
    fun updaterRedirectNeverDowngradesHttps() {
        assertFalse(Updater.redirectAllowed("https://github.com/x", "http://evil.example/x"))
        assertTrue(Updater.redirectAllowed("https://github.com/x", "https://cdn.example/x"))
        assertTrue(Updater.redirectAllowed("http://example.com/x", "https://example.com/x"))
    }

    @Test
    fun updaterDownloadIntegrityChecks() {
        assertTrue(Updater.downloadExceeded(totalBytes = 100L, downloadedBytes = 101L))
        assertFalse(Updater.downloadExceeded(totalBytes = 100L, downloadedBytes = 100L))
        assertFalse(Updater.downloadExceeded(totalBytes = 0L, downloadedBytes = 999L))
        assertTrue(Updater.existingTargetValid(100L, 100L, sha256Matches = true))
        assertTrue(Updater.existingTargetValid(100L, 0L, sha256Matches = null))
        assertFalse(Updater.existingTargetValid(99L, 100L, sha256Matches = true))
        assertFalse(Updater.existingTargetValid(100L, 100L, sha256Matches = false))
        assertFalse(Updater.existingTargetValid(0L, 0L, sha256Matches = null))
    }

    private fun tempDir(): File = Files.createTempDirectory("pulse-repo-test").toFile()

    private fun sampleData() = LibraryData(
        tracks = listOf(Track(id = "a", path = "/m/歌.mp3", title = "歌", favorite = true)),
    )

    @Test
    fun corruptLibraryRestoresLastKnownGood() {
        val dir = tempDir()
        val repo = LibraryRepository(dir)
        repo.save(sampleData())
        File(dir, "library.json").writeText("{corrupt")
        val loaded = LibraryRepository(dir).load()
        assertEquals(listOf("a"), loaded.tracks.map { it.id })
        assertTrue(loaded.tracks.single().favorite)
        // Main file rewritten from the last-known-good copy.
        assertTrue(File(dir, "library.json").readText().contains("\"a\""))
    }

    @Test
    fun corruptBackupsDedupeByBytesAndPruneToTwo() {
        val dir = tempDir()
        val corrupt = "{損壞的內容損壞的內容"
        File(dir, "library.json").writeText(corrupt)
        File(dir, "library.json.corrupt-1000.bak").writeText(corrupt)
        val repo = LibraryRepository(dir)
        repo.load()
        repo.load()
        val backups = dir.listFiles()!!.filter { it.name.contains(".corrupt-") }
        assertEquals(1, backups.size)
    }

    @Test
    fun corruptBackupsPrunedToNewestTwo() {
        val dir = tempDir()
        val repo = LibraryRepository(dir)
        repo.save(sampleData())
        for (stamp in listOf(1000L, 2000L, 3000L, 4000L)) {
            val backup = File(dir, "library.json.corrupt-$stamp.bak")
            backup.writeText("{old-$stamp")
            backup.setLastModified(stamp)
        }
        File(dir, "library.json").writeText("{new-corruption")
        repo.load()
        val backups = dir.listFiles()!!.filter { it.name.contains(".corrupt-") }
        assertEquals(2, backups.size)
    }
}
