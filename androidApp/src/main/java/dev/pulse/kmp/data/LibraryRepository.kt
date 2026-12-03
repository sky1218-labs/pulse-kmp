package dev.pulse.kmp.data

import java.io.File
import kotlinx.serialization.json.Json

/**
 * Library persistence: `library.json` (debounced) plus separate `playback-state.json`
 * so progress updates never rewrite the whole library (docs/DECISIONS.md (f)).
 * Writes go via temp file + rename so a crash mid-write cannot corrupt the good copy.
 */
class LibraryRepository(private val dir: File) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(dir, "library.json")
    private val playbackStateFile = File(dir, "playback-state.json")

    fun load(): LibraryData {
        return try {
            if (!file.exists()) return LibraryData()
            json.decodeFromString(LibraryData.serializer(), file.readText())
        } catch (t: Throwable) {
            // Keep a timestamped backup for manual recovery instead of silently dropping the library.
            backupCorrupt(file)
            LibraryData()
        }
    }

    private fun backupCorrupt(target: File) {
        try {
            if (!target.exists()) return
            val stamp = System.currentTimeMillis()
            target.copyTo(File(dir, target.name + ".corrupt-" + stamp + ".bak"), overwrite = false)
        } catch (t: Throwable) {
            // Backup is best-effort; startup must go on.
        }
    }

    fun save(data: LibraryData) {
        writeAtomically(file, json.encodeToString(LibraryData.serializer(), data))
    }

    /** Null when no playback-state file exists yet (first run). */
    fun loadPlaybackState(): PlaybackStateData? {
        return try {
            if (!playbackStateFile.exists()) return null
            json.decodeFromString(PlaybackStateData.serializer(), playbackStateFile.readText())
        } catch (t: Throwable) {
            backupCorrupt(playbackStateFile)
            null
        }
    }

    fun savePlaybackState(state: PlaybackStateData) {
        writeAtomically(
            playbackStateFile,
            json.encodeToString(PlaybackStateData.serializer(), state),
        )
    }

    private fun writeAtomically(target: File, text: String) {
        try {
            dir.mkdirs()
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (t: Throwable) {
            // Persistence must never crash playback; the next save retries.
        }
    }
}
