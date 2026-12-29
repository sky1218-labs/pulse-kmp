package dev.pulse.kmp.data

import kotlinx.serialization.Serializable

@Serializable
data class Track(
    val id: String,
    val path: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val addedAt: Long = 0L,
    val favorite: Boolean = false,
    /** MediaStore content URI captured at scan time; preferred over [path] — scoped storage can deny raw paths (docs/DECISIONS.md (i)). */
    val contentUri: String = "",
    /** Current file name from MediaStore DISPLAY_NAME (additive field; blank in older library files). */
    val fileName: String = "",
) {
    /**
     * What the UI shows: the current file name, not the MediaStore TITLE.
     * TITLE is an embedded tag (or a stale scan-derived value) and does not
     * follow an external rename, so a renamed download kept showing its old
     * name even after a rescan (docs/DECISIONS.md (ap)). The tag stays in
     * [title] for search.
     */
    val displayTitle: String
        get() = fileNameStem(fileName).ifBlank { fileNameStem(path) }.ifBlank { title }

    companion object {
        /** "a.b.mp3" -> "a.b"; a leading dot or no extension keeps the name. */
        fun fileNameStem(nameOrPath: String): String {
            val name = nameOrPath.substringAfterLast('/').substringAfterLast('\\')
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }
    }

    val playableUri: String get() = contentUri.ifBlank { path }
}

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** Non-blank = auto folder playlist for this parent folder; blank = user playlist. Additive field. */
    val folderPath: String = "",
)

@Serializable
data class Settings(
    val defaultVolume: Float = 1.0f,
    val defaultPlaybackSpeed: Float = 1.0f,
    val skipForwardSeconds: Int = 30,
    val skipBackwardSeconds: Int = 10,
    val sleepTimerFadeOutEnabled: Boolean = true,
    val sleepTimerFadeOutSeconds: Int = 5,
    val repeatMode: String = "all",
    val shuffleEnabled: Boolean = false,
    val librarySortKey: String = "title",
    val librarySortDir: String = "asc",
    val playlistSortKey: String = "recent",
    val playlistSortDir: String = "desc",
    /** Legacy folder-scan setting, kept for additive schema compatibility; auto-scan ignores it. */
    val monitoredFolders: List<String> = emptyList(),
    val autoUpdateEnabled: Boolean = true,
    val locale: String = "zh-TW",
    /** Null follows the system theme; true/false force dark/light. */
    val darkMode: Boolean? = null,
    val autoResume: Boolean = true,
    val resumePlaybackOnTrackTap: Boolean = true,
    /**
     * Playback-position mode (DECISIONS (as)): "off" never records or
     * resumes, "ask" records and prompts jump-or-restart on landing,
     * "auto" records and jumps straight to the saved position (the
     * default, matching pre-mode behaviour). Empty = unset in a
     * pre-mode file; [dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored]
     * then maps the legacy resume-on-tap preference. Additive field.
     */
    val playbackPositionMode: String = "",
    val navigateToPlayerOnResume: Boolean = false,
    val hapticsEnabled: Boolean = true,
    /** Last direction in the playlist track-sort dialog; only remembers the opening direction, never re-sorts. */
    val playlistTrackSortDir: String = "asc",
)

@Serializable
data class LibraryData(
    /** Additive-only: new fields must keep defaults so older builds can still read newer files. */
    val schemaVersion: Int = 1,
    val tracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val settings: Settings = Settings(),
    /** Legacy import source only; SQLite is the position authority, saves write this empty. */
    val positions: Map<String, Long> = emptyMap(),
    val lastQueueIds: List<String> = emptyList(),
    val lastCurrentId: String = "",
    val lastPositionMs: Long = 0L,
    /** Folder paths whose auto playlist the user deleted; scans must not recreate them. Additive field. */
    val deletedFolderPaths: List<String> = emptyList(),
)

/** Session state in `playback-state.json` (docs/DECISIONS.md (f)); overlays [LibraryData] copies on load. */
@Serializable
data class PlaybackStateData(
    val schemaVersion: Int = 1,
    val positions: Map<String, Long> = emptyMap(),
    val lastQueueIds: List<String> = emptyList(),
    val lastCurrentId: String = "",
    val lastPositionMs: Long = 0L,
)
