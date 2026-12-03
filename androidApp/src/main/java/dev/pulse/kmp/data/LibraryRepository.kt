package dev.pulse.kmp.data

import java.io.File
import kotlinx.serialization.json.Json

/**
 * The library is one JSON document (`library.json`): simple,
 * inspectable, writes debounced by the
 * ViewModel. High-frequency playback session state lives in a separate
 * small document (`playback-state.json`) so progress updates never
 * rewrite the whole library (see docs/DECISIONS.md (f)).
 *
 * All writes go to a temp file and are renamed over the target so a
 * crash mid-write cannot corrupt the previous good copy.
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
            // Isolate the unreadable file instead of silently dropping
            // the user's library: keep a timestamped backup so the data
            // can be recovered by hand, then start empty (1.0.0).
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
