package dev.pulse.kmp.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * Library persistence: `library.json` (debounced) plus separate `playback-state.json`
 * so progress updates never rewrite the whole library (docs/DECISIONS.md (f)).
 * Writes go via temp file + rename so a crash mid-write cannot corrupt the good copy.
 * Several instances share these files in one process, so all access is serialized
 * on a process-wide lock and temp names are unique per write.
 */
class LibraryRepository(private val dir: File) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(dir, "library.json")
    private val playbackStateFile = File(dir, "playback-state.json")

    fun load(): LibraryData = synchronized(LOCK) {
        // Process-wide parse cache: startup used to fully parse
        // library.json in the ViewModel, twice in the playback
        // service settings path, and again on resumption/favourite
        // checks. Keyed by (mtime, length); our own saves refresh it.
        val stamp = stampOf(file)
        cachedLibrary?.let { (path, cachedStamp, data) ->
            if (path == file.absolutePath && stamp != null && stamp == cachedStamp) {
                return data
            }
        }
        // Normalize on load: duplicate ids in a corrupt/hand-edited
        // file crash keyed lists before any rescan can fold them.
        val loaded = loadLocked(file, LibraryData.serializer())
            ?.let { LibraryNormalize.normalize(it) }
        if (loaded != null) {
            stampOf(file)?.let { cachedLibrary = Triple(file.absolutePath, it, loaded) }
        }
        loaded ?: LibraryData()
    }

    private fun stampOf(target: File): Pair<Long, Long>? =
        if (target.exists()) target.lastModified() to target.length() else null

    fun save(data: LibraryData) {
        synchronized(LOCK) {
            // SQLite is the sole position authority: JSON positions are a
            // legacy import source only and are always written empty, so a
            // deleted/rewound SQLite position can never resurrect from JSON.
            val stored = data.copy(positions = emptyMap())
            val text = json.encodeToString(LibraryData.serializer(), stored)
            if (writeAtomicallyLocked(file, text)) {
                // Last-known-good copy: if the main file is later
                // corrupted, load restores this instead of starting
                // from an empty library.
                writeAtomicallyLocked(lastGoodFile(file), text)
                stampOf(file)?.let { cachedLibrary = Triple(file.absolutePath, it, stored) }
            }
        }
    }

    /** Null when no playback-state file exists yet (first run). */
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
                cachedPlaybackState = Triple(playbackStateFile.absolutePath, it, loaded)
            }
        }
        loaded
    }

    /**
     * Persist session state. Periodic progress writes pass
     * [fsync] = false: the atomic rename still protects readers, and
     * the next forced save (pause/background/teardown) fsyncs, so a
     * power loss can only lose the last few seconds of position.
     */
    fun savePlaybackState(state: PlaybackStateData, fsync: Boolean = true) {
        synchronized(LOCK) {
            val stored = state.copy(positions = emptyMap())
            if (writeAtomicallyLocked(
                    playbackStateFile,
                    json.encodeToString(PlaybackStateData.serializer(), stored),
                    fsync = fsync,
                )
            ) {
                stampOf(playbackStateFile)?.let {
                    cachedPlaybackState = Triple(playbackStateFile.absolutePath, it, stored)
                }
            }
        }
    }

    /** Explicit user clear overrides the load-failure save block. */
    fun unblockForExplicitClear() {
        synchronized(LOCK) {
            blockedPaths.remove(file.absolutePath)
            blockedPaths.remove(playbackStateFile.absolutePath)
        }
    }

    /** Drop the persisted session so cleared data cannot resurrect on restart. */
    fun clearPlaybackState() {
        synchronized(LOCK) {
            cachedPlaybackState = null
            blockedPaths.remove(playbackStateFile.absolutePath)
            try {
                playbackStateFile.delete()
            } catch (t: Throwable) {
                // Best effort; a stale session degrades to an empty queue on load.
            }
        }
    }

    /**
     * Decode [target]; on corruption keep one backup of the bad bytes, then try
     * the newest parseable `.corrupt-*.bak` before giving up (null).
     */
    private fun <T> loadLocked(target: File, serializer: KSerializer<T>): T? {
        if (!target.exists()) {
            blockedPaths.remove(target.absolutePath)
            return null
        }
        val text = try {
            target.readText()
        } catch (t: Throwable) {
            // Read failure is not "missing": the good file may still be there.
            // Block saves to it (process-wide) so an empty in-memory copy can
            // never overwrite it; a later successful load unblocks.
            blockedPaths += target.absolutePath
            return null
        }
        try {
            val decoded = json.decodeFromString(serializer, text)
            blockedPaths.remove(target.absolutePath)
            return decoded
        } catch (t: Throwable) {
            backupCorruptLocked(target, text)
        }
        // Prefer the last-known-good copy written on every successful
        // save; corrupt-file backups are the older fallback.
        val backups = (listOf(lastGoodFile(target)) + (dir.listFiles()
            ?.filter { it.name.startsWith(target.name + ".corrupt-") && it.name.endsWith(".bak") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()))
            .filter { it.exists() }
        for (backup in backups) {
            try {
                val backupText = backup.readText()
                val restored = json.decodeFromString(serializer, backupText)
                blockedPaths.remove(target.absolutePath)
                writeAtomicallyLocked(target, backupText)
                return restored
            } catch (t: Throwable) {
                // Try the next-oldest backup.
            }
        }
        // Unrecoverable corruption: keep the bytes for manual recovery
        // instead of letting the next save replace them with an empty copy.
        blockedPaths += target.absolutePath
        return null
    }

    private fun lastGoodFile(target: File): File = File(dir, target.name + ".lastgood.bak")

    private fun backupCorruptLocked(target: File, text: String) {
        try {
            // Same corrupt bytes seen again (e.g. every track change): one backup is enough.
            // Compare byte length, not char length: multibyte text made
            // the length pre-check always miss and backups pile up.
            val byteLength = text.toByteArray(Charsets.UTF_8).size.toLong()
            val alreadyBackedUp = dir.listFiles()
                ?.any {
                    it.name.startsWith(target.name + ".corrupt-") && it.name.endsWith(".bak") &&
                        it.length() == byteLength &&
                        try {
                            it.readText() == text
                        } catch (t: Throwable) {
                            false
                        }
                } == true
            if (!alreadyBackedUp) {
                val stamp = System.currentTimeMillis()
                File(dir, target.name + ".corrupt-" + stamp + ".bak").writeText(text)
            }
            // Keep only the newest two corrupt backups.
            dir.listFiles()
                ?.filter { it.name.startsWith(target.name + ".corrupt-") && it.name.endsWith(".bak") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(2)
                ?.forEach { it.delete() }
        } catch (t: Throwable) {
            // Backup is best-effort; startup must go on.
        }
    }

    private fun writeAtomicallyLocked(target: File, text: String, fsync: Boolean = true): Boolean {
        if (target.absolutePath in blockedPaths) return false
        var tmp: File? = null
        try {
            dir.mkdirs()
            val tmpFile = File(dir, target.name + ".tmp-" + UUID.randomUUID())
            tmp = tmpFile
            FileOutputStream(tmpFile).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                if (fsync) out.fd.sync()
            }
            // Atomic replace: readers never see a missing/truncated file,
            // and a failed move leaves the previous good copy untouched.
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                try {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (t: Throwable) {
                    Files.move(
                        tmpFile.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } else if (!tmpFile.renameTo(target)) {
                // Pre-26 fallback: rename-over is atomic on the same
                // filesystem on Android; only if it refuses do we swap
                // via a backup so the good copy is never just deleted.
                val backup = File(dir, target.name + ".bak-" + UUID.randomUUID())
                val hadTarget = target.exists()
                if (hadTarget && !target.renameTo(backup)) {
                    throw java.io.IOException("cannot move ${target.name} aside")
                }
                if (!tmpFile.renameTo(target)) {
                    if (hadTarget) backup.renameTo(target)
                    throw java.io.IOException("cannot replace ${target.name}")
                }
                backup.delete()
            }
            return true
        } catch (t: Throwable) {
            // Persistence must never crash playback; the next save retries.
            return false
        } finally {
            try {
                tmp?.delete()
            } catch (t: Throwable) {
                // Leftover temp files are harmless.
            }
        }
    }

    private companion object {
        val LOCK = Any()

        /** Paths whose last load failed; saves must not overwrite them. Guarded by [LOCK]. */
        val blockedPaths = mutableSetOf<String>()

        /** Parse caches: (absolute path, (mtime, length) stamp, value). Guarded by [LOCK]. */
        var cachedLibrary: Triple<String, Pair<Long, Long>, LibraryData>? = null
        var cachedPlaybackState: Triple<String, Pair<Long, Long>, PlaybackStateData>? = null
    }
}
