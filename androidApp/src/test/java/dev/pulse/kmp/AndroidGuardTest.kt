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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android-side guards: file reachability, updater integrity, library recovery. */
class AndroidGuardTest {

    @Test
    fun reachabilityClassifiesZeroByteAndMissingFiles() {
        assertEquals(
            Scanner.Reachability.UNKNOWN,
            Scanner.reachabilityForFile(isFile = true, lengthBytes = 0L, fileExists = true, hasContentUri = false),
        )
        assertEquals(
            Scanner.Reachability.REACHABLE,
            Scanner.reachabilityForFile(isFile = true, lengthBytes = 10L, fileExists = true, hasContentUri = false),
        )
        assertEquals(
            Scanner.Reachability.GONE,
            Scanner.reachabilityForFile(isFile = false, lengthBytes = 0L, fileExists = false, hasContentUri = false),
        )
        assertNull(Scanner.reachabilityForFile(false, 0L, fileExists = false, hasContentUri = true))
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
    fun downloadIntegrityAcceptsValidAndRejectsInvalid() {
        assertTrue(Updater.downloadExceeded(totalBytes = 100L, downloadedBytes = 101L))
        assertFalse(Updater.downloadExceeded(totalBytes = 100L, downloadedBytes = 100L))
        assertFalse(Updater.downloadExceeded(totalBytes = 0L, downloadedBytes = 999L))
        assertTrue(Updater.existingTargetValid(100L, 100L, sha256Matches = true))
        assertFalse(Updater.existingTargetValid(100L, 0L, sha256Matches = null))
        assertFalse(Updater.existingTargetValid(99L, 100L, sha256Matches = true))
        assertFalse(Updater.existingTargetValid(100L, 100L, sha256Matches = false))
        assertFalse(Updater.existingTargetValid(0L, 0L, sha256Matches = null))
    }

    private fun newTempDirectory(): File = Files.createTempDirectory("pulse-repo-test").toFile()

    private fun libraryWithOneFavoriteTrack() = LibraryData(
        tracks = listOf(Track(id = "a", path = "/m/歌.mp3", title = "歌", favorite = true)),
    )

    private fun corruptBackups(directory: File): List<File> =
        directory.listFiles()!!.filter { it.name.contains(".corrupt-") }

    @Test
    fun corruptLibraryRestoresLastKnownGood() {
        val directory = newTempDirectory()
        val repository = LibraryRepository(directory)
        repository.save(libraryWithOneFavoriteTrack())
        File(directory, "library.json").writeText("{corrupt")
        val loaded = LibraryRepository(directory).load()
        assertEquals(listOf("a"), loaded.tracks.map { it.id })
        assertTrue(loaded.tracks.single().favorite)
        assertTrue(File(directory, "library.json").readText().contains("\"a\""))
    }

    @Test
    fun corruptBackupsDeduplicateIdenticalBytes() {
        val directory = newTempDirectory()
        val corrupt = "{損壞的內容損壞的內容"
        File(directory, "library.json").writeText(corrupt)
        File(directory, "library.json.corrupt-1000.bak").writeText(corrupt)
        val repository = LibraryRepository(directory)
        repository.load()
        repository.load()
        val backups = corruptBackups(directory)
        assertEquals(1, backups.size)
    }

    @Test
    fun corruptBackupsPruneToNewestTwo() {
        val directory = newTempDirectory()
        val repository = LibraryRepository(directory)
        repository.save(libraryWithOneFavoriteTrack())
        for (timestamp in listOf(1000L, 2000L, 3000L, 4000L)) {
            val backup = File(directory, "library.json.corrupt-$timestamp.bak")
            backup.writeText("{old-$timestamp")
            backup.setLastModified(timestamp)
        }
        File(directory, "library.json").writeText("{new-corruption")
        repository.load()
        val backups = corruptBackups(directory)
        assertEquals(2, backups.size)
    }
}
