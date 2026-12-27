package dev.pulse.kmp.data

import java.io.File
import java.io.FileOutputStream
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
        loadLocked(file, LibraryData.serializer()) ?: LibraryData()
    }

    fun save(data: LibraryData) {
        synchronized(LOCK) {
            writeAtomicallyLocked(file, json.encodeToString(LibraryData.serializer(), data))
        }
    }

    /** Null when no playback-state file exists yet (first run). */
    fun loadPlaybackState(): PlaybackStateData? = synchronized(LOCK) {
        loadLocked(playbackStateFile, PlaybackStateData.serializer())
    }

    fun savePlaybackState(state: PlaybackStateData) {
        synchronized(LOCK) {
            writeAtomicallyLocked(
                playbackStateFile,
                json.encodeToString(PlaybackStateData.serializer(), state),
            )
        }
    }

    /** Drop the persisted session so cleared data cannot resurrect on restart. */
    fun clearPlaybackState() {
        synchronized(LOCK) {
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
        if (!target.exists()) return null
        val text = try {
            target.readText()
        } catch (t: Throwable) {
            return null
        }
        try {
            return json.decodeFromString(serializer, text)
        } catch (t: Throwable) {
            backupCorruptLocked(target, text)
        }
        val backups = dir.listFiles()
            ?.filter { it.name.startsWith(target.name + ".corrupt-") && it.name.endsWith(".bak") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        for (backup in backups) {
            try {
                val backupText = backup.readText()
                val restored = json.decodeFromString(serializer, backupText)
                writeAtomicallyLocked(target, backupText)
                return restored
            } catch (t: Throwable) {
                // Try the next-oldest backup.
            }
        }
        return null
    }

    private fun backupCorruptLocked(target: File, text: String) {
        try {
            // Same corrupt bytes seen again (e.g. every track change): one backup is enough.
            val alreadyBackedUp = dir.listFiles()
                ?.any {
                    it.name.startsWith(target.name + ".corrupt-") && it.name.endsWith(".bak") &&
                        it.length() == text.length.toLong() &&
                        try {
                            it.readText() == text
                        } catch (t: Throwable) {
                            false
                        }
                } == true
            if (alreadyBackedUp) return
            val stamp = System.currentTimeMillis()
            File(dir, target.name + ".corrupt-" + stamp + ".bak").writeText(text)
        } catch (t: Throwable) {
            // Backup is best-effort; startup must go on.
        }
    }

    private fun writeAtomicallyLocked(target: File, text: String) {
        var tmp: File? = null
        try {
            dir.mkdirs()
            val tmpFile = File(dir, target.name + ".tmp-" + UUID.randomUUID())
            tmp = tmpFile
            FileOutputStream(tmpFile).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!tmpFile.renameTo(target)) {
                // Some filesystems refuse rename-over; drop the old copy and retry once.
                target.delete()
                if (!tmpFile.renameTo(target)) {
                    target.writeText(text)
                }
            }
        } catch (t: Throwable) {
            // Persistence must never crash playback; the next save retries.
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
    }
}
