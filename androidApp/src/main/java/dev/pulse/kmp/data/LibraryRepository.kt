package dev.pulse.kmp.data

import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * `library.json` plus a separate `playback-state.json`, so progress updates
 * never rewrite the whole library (DECISIONS (f)). Writes are temp-file +
 * rename; instances share the files, so access is serialized process-wide.
 */
class LibraryRepository(private val directory: File) {

    private data class FileStamp(val lastModifiedMs: Long, val lengthBytes: Long)

    private data class CachedValue<T>(val path: String, val stamp: FileStamp, val value: T)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(directory, "library.json")
    private val playbackStateFile = File(directory, "playback-state.json")

    fun load(): LibraryData = synchronized(LOCK) {
        // Process-wide parse cache (several startup paths load this file),
        // keyed by file stamp; our own saves refresh it.
        val stamp = stampOf(file)
        cachedLibrary?.let { (path, cachedStamp, data) ->
            if (path == file.absolutePath && stamp != null && stamp == cachedStamp) {
                return data
            }
        }
        // Duplicate ids in a corrupt/hand-edited file crash keyed lists
        // before any rescan can fold them.
        val loaded = loadLocked(file, LibraryData.serializer())
            ?.let { LibraryNormalize.normalize(it) }
        if (loaded != null) {
            stampOf(file)?.let { cachedLibrary = CachedValue(file.absolutePath, it, loaded) }
        }
        loaded ?: LibraryData()
    }

    private fun stampOf(target: File): FileStamp? =
        if (target.exists()) FileStamp(target.lastModified(), target.length()) else null

    fun save(data: LibraryData) {
        synchronized(LOCK) {
            // SQLite is the position authority; JSON positions are legacy
            // import only and always written empty so they cannot resurrect.
            val stored = data.copy(positions = emptyMap())
            val text = json.encodeToString(LibraryData.serializer(), stored)
            if (writeAtomicallyLocked(file, text)) {
                // Last-known-good copy for corruption recovery on load.
                writeAtomicallyLocked(lastGoodFile(file), text)
                stampOf(file)?.let { cachedLibrary = CachedValue(file.absolutePath, it, stored) }
            }
        }
    }

    fun loadPlaybackState(): PlaybackStateData? = synchronized(LOCK) {
        val stamp = stampOf(playbackStateFile)
        cachedPlaybackState?.let { (path, cachedStamp, data) ->
            if (path == playbackStateFile.absolutePath && stamp != null && stamp == cachedStamp) {
                return data
            }
        }
        val loaded = loadLocked(playbackStateFile, PlaybackStateData.serializer())
        if (loaded != null) {
            stampOf(playbackStateFile)?.let {
                cachedPlaybackState = CachedValue(playbackStateFile.absolutePath, it, loaded)
            }
        }
        loaded
    }

    // Periodic writes pass shouldFsync=false (rename still protects readers);
    // the next forced save fsyncs, bounding power-loss to a few seconds.
    fun savePlaybackState(state: PlaybackStateData, shouldFsync: Boolean = true) {
        synchronized(LOCK) {
            val stored = state.copy(positions = emptyMap())
            if (writeAtomicallyLocked(
                    playbackStateFile,
                    json.encodeToString(PlaybackStateData.serializer(), stored),
                    shouldFsync = shouldFsync,
                )
            ) {
                stampOf(playbackStateFile)?.let {
                    cachedPlaybackState = CachedValue(playbackStateFile.absolutePath, it, stored)
                }
            }
        }
    }

    // An explicit user clear overrides the load-failure save block.
    fun unblockForExplicitClear() {
        synchronized(LOCK) {
            blockedPaths.remove(file.absolutePath)
            blockedPaths.remove(playbackStateFile.absolutePath)
        }
    }

    // Drop the persisted session so cleared data cannot resurrect.
    fun clearPlaybackState() {
        synchronized(LOCK) {
            cachedPlaybackState = null
            blockedPaths.remove(playbackStateFile.absolutePath)
            try {
                playbackStateFile.delete()
            } catch (ignored: Throwable) {
                // Best effort; a stale session degrades to an empty queue.
            }
        }
    }

    // On corruption: back up the bad bytes, then try last-known-good and
    // corrupt backups (newest first) before giving up (null).
    private fun <T> loadLocked(target: File, serializer: KSerializer<T>): T? {
        if (!target.exists()) {
            blockedPaths.remove(target.absolutePath)
            return null
        }
        val text = try {
            target.readText()
        } catch (ignored: Throwable) {
            // Read failure is not "missing": block saves so an empty
            // in-memory copy cannot overwrite a still-good file.
            blockedPaths += target.absolutePath
            return null
        }
        try {
            val decoded = json.decodeFromString(serializer, text)
            blockedPaths.remove(target.absolutePath)
            return decoded
        } catch (ignored: Throwable) {
            backupCorruptLocked(target, text)
        }
        val backups = (listOf(lastGoodFile(target)) + corruptBackups(target))
            .filter { it.exists() }
        for (backup in backups) {
            try {
                val backupText = backup.readText()
                val restored = json.decodeFromString(serializer, backupText)
                blockedPaths.remove(target.absolutePath)
                writeAtomicallyLocked(target, backupText)
                return restored
            } catch (ignored: Throwable) {
                // Try the next backup.
            }
        }
        // Keep unrecoverable bytes for manual recovery; block overwriting.
        blockedPaths += target.absolutePath
        return null
    }

    private fun lastGoodFile(target: File): File = File(directory, target.name + ".lastgood.bak")

    /** Corrupt backups for [target], newest first. Caller holds [LOCK]. */
    private fun corruptBackups(target: File): List<File> =
        directory.listFiles()
            ?.filter { it.name.startsWith(target.name + ".corrupt-") && it.name.endsWith(".bak") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    private fun backupCorruptLocked(target: File, text: String) {
        try {
            // One backup per distinct corrupt content. Compare byte length,
            // not char length, or multibyte text always misses the pre-check.
            val byteLength = text.toByteArray(Charsets.UTF_8).size.toLong()
            val alreadyBackedUp = corruptBackups(target).any {
                it.length() == byteLength &&
                    try {
                        it.readText() == text
                    } catch (ignored: Throwable) {
                        false
                    }
            }
            if (!alreadyBackedUp) {
                val timestampMs = System.currentTimeMillis()
                File(directory, target.name + ".corrupt-" + timestampMs + ".bak").writeText(text)
            }
            corruptBackups(target).drop(MAX_CORRUPT_BACKUPS).forEach { it.delete() }
        } catch (ignored: Throwable) {
            // Backup is best-effort; startup must go on.
        }
    }

    private fun writeAtomicallyLocked(target: File, text: String, shouldFsync: Boolean = true): Boolean {
        if (target.absolutePath in blockedPaths) return false
        var temporaryFile: File? = null
        try {
            directory.mkdirs()
            val tmpFile = File(directory, target.name + ".tmp-" + UUID.randomUUID())
            temporaryFile = tmpFile
            FileOutputStream(tmpFile).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.flush()
                if (shouldFsync) output.fd.sync()
            }
            // Atomic replace: readers never see a missing/truncated file.
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (ignored: Throwable) {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } else if (!tmpFile.renameTo(target)) {
                // Pre-26: rename-over is atomic on one filesystem; if it
                // refuses, swap via a backup so the good copy survives.
                val backup = File(directory, target.name + ".bak-" + UUID.randomUUID())
                val targetExisted = target.exists()
                if (targetExisted && !target.renameTo(backup)) {
                    throw java.io.IOException("cannot move ${target.name} aside")
                }
                if (!tmpFile.renameTo(target)) {
                    if (targetExisted) backup.renameTo(target)
                    throw java.io.IOException("cannot replace ${target.name}")
                }
                backup.delete()
            }
            return true
        } catch (ignored: Throwable) {
            // Persistence must never crash playback; the next save retries.
            return false
        } finally {
            try {
                temporaryFile?.delete()
            } catch (ignored: Throwable) {
                // Leftover temp files are harmless.
            }
        }
    }

    private companion object {
        val LOCK = Any()

        const val MAX_CORRUPT_BACKUPS = 2

        // Paths whose last load failed; saves must not overwrite them.
        val blockedPaths = mutableSetOf<String>()

        // Parse caches, guarded by LOCK like everything above.
        var cachedLibrary: CachedValue<LibraryData>? = null
        var cachedPlaybackState: CachedValue<PlaybackStateData>? = null
    }
}
