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
    /**
     * MediaStore content URI (`content://media/external/audio/media/<id>`)
     * captured at scan time. Playback and artwork extraction prefer this
     * over the raw file [path]: under scoped storage a content URI is
     * always readable with READ_MEDIA_AUDIO, while direct file-path
     * access to other apps' media can be denied (docs/DECISIONS.md (i)).
     * Empty for tracks scanned before this field existed; the next
     * auto-scan fills it in (additive schema change).
     */
    val contentUri: String = "",
) {
    val displayTitle: String get() = title.ifBlank { path.substringAfterLast('/') }

    /** URI to hand to the player / artwork extractor. */
    val playableUri: String get() = contentUri.ifBlank { path }
}

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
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
    /**
     * Theme override (Flutter original: darkMode switch). Null follows
     * the system theme — the KMP default before this setting existed;
     * true/false force dark/light.
     */
    val darkMode: Boolean? = null,
    /** Resume playing the restored queue when the app opens (Flutter default: on). */
    val autoResume: Boolean = true,
    /** Tapping a track resumes its saved position instead of starting over. */
    val resumePlaybackOnTrackTap: Boolean = true,
    /** When the app returns to foreground while playing, open the player page. */
    val navigateToPlayerOnResume: Boolean = false,
    /** Light haptic feedback on taps/toggles/sliders (v1.0.8). Default on. */
    val hapticsEnabled: Boolean = true,
    /**
     * Last direction chosen in the playlist-detail track-sort dialog
     * (v1.0.8). The dialog is a one-shot reorder of the manual order;
     * this only remembers which direction the dialog opens with — it
     * never re-sorts on its own, so manual drag order is unaffected.
     */
    val playlistTrackSortDir: String = "asc",
)

@Serializable
data class LibraryData(
    /**
     * Format version of this document. Additive-only evolution: new
     * fields must keep defaults so older builds (which decode with
     * ignoreUnknownKeys) can still read newer files.
     */
    val schemaVersion: Int = 1,
    val tracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val settings: Settings = Settings(),
    /** Saved playback position per track id (resume). */
    val positions: Map<String, Long> = emptyMap(),
    /** Last session, for the resume prompt / restore. */
    val lastQueueIds: List<String> = emptyList(),
    val lastCurrentId: String = "",
    val lastPositionMs: Long = 0L,
)

/**
 * High-frequency playback session state, persisted separately from
 * [LibraryData] in `playback-state.json` (see docs/DECISIONS.md (f)):
 * progress updates must not rewrite the whole library document.
 * On load, values here overlay the (possibly staler) copies inside
 * `library.json`; the library file keeps its copies as a fallback.
 */
@Serializable
data class PlaybackStateData(
    /** Format version; additive-only like [LibraryData.schemaVersion]. Files
     * written before 1.0.2 lack this field and decode with the default. */
    val schemaVersion: Int = 1,
    val positions: Map<String, Long> = emptyMap(),
    val lastQueueIds: List<String> = emptyList(),
    val lastCurrentId: String = "",
    val lastPositionMs: Long = 0L,
)
