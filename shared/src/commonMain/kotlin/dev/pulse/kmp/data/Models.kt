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
) {
    val displayTitle: String get() = title.ifBlank { path.substringAfterLast('/') }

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
