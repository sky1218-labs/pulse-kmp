package dev.pulse.kmp.data

/**
 * Load-time normalization of persisted library data. A corrupt or
 * hand-edited library.json can carry duplicate track/playlist ids,
 * which crash keyed lazy lists (duplicate key) before any rescan gets
 * a chance to fold them; folding here keeps the first row canonical
 * and merges the duplicate's favourite / earlier addedAt / references
 * into it, mirroring the rescan merge (ScanMerge).
 */
object LibraryNormalize {

    /** MediaStore writes "<unknown>" for missing artist/album tags. */
    fun normalizeMetadata(value: String): String =
        if (value.trim().equals("<unknown>", ignoreCase = true)) "" else value

    fun normalize(data: LibraryData): LibraryData {
        val idRemap = mutableMapOf<String, String>()
        val tracks = mutableListOf<Track>()
        val indexByPath = mutableMapOf<String, Int>()
        val usedIds = mutableSetOf<String>()
        for (raw in data.tracks) {
            val path = MediaPaths.canonicalize(raw.path)
            if (path.isEmpty() || raw.id.isBlank()) continue
            val track = raw.copy(
                path = path,
                artist = normalizeMetadata(raw.artist),
                album = normalizeMetadata(raw.album),
            )
            val existingIndex = indexByPath[path]
            when {
                existingIndex != null -> {
                    val canonical = tracks[existingIndex]
                    if (track.id != canonical.id) idRemap[track.id] = canonical.id
                    tracks[existingIndex] = foldDuplicate(canonical, track)
                }
                track.id in usedIds -> {
                    // Same id, different path: keep both under a unique
                    // id (ScanMerge does the same) instead of dropping
                    // a track or crashing a keyed list.
                    var candidate = track.id + "_dup_" + path.hashCode().toString(16)
                    var suffix = 2
                    while (candidate in usedIds) {
                        candidate = track.id + "_dup_" + path.hashCode().toString(16) + "_" + suffix
                        suffix++
                    }
                    val renamed = track.copy(id = candidate)
                    indexByPath[path] = tracks.size
                    tracks += renamed
                    usedIds += candidate
                }
                else -> {
                    indexByPath[path] = tracks.size
                    tracks += track
                    usedIds += track.id
                }
            }
        }

        val playlists = mutableListOf<Playlist>()
        val playlistIndexById = mutableMapOf<String, Int>()
        for (raw in data.playlists) {
            if (raw.id.isBlank()) continue
            val ids = raw.trackIds.map { idRemap[it] ?: it }.distinct()
            val existingIndex = playlistIndexById[raw.id]
            if (existingIndex == null) {
                playlistIndexById[raw.id] = playlists.size
                playlists += raw.copy(trackIds = ids)
            } else {
                val canonical = playlists[existingIndex]
                playlists[existingIndex] = canonical.copy(
                    trackIds = (canonical.trackIds + ids).distinct(),
                    createdAt = listOf(canonical.createdAt, raw.createdAt)
                        .filter { it > 0L }.minOrNull() ?: canonical.createdAt,
                    updatedAt = maxOf(canonical.updatedAt, raw.updatedAt),
                    folderPath = canonical.folderPath.ifBlank { raw.folderPath },
                )
            }
        }

        val positions = mutableMapOf<String, Long>()
        for ((id, pos) in data.positions) {
            if (pos <= 0L) continue
            val canonicalId = idRemap[id] ?: id
            val kept = ResumeLogic.remapPositionValue(pos, positions[canonicalId])
            if (kept != null) positions[canonicalId] = kept
        }
        val lastCurrentId = idRemap[data.lastCurrentId] ?: data.lastCurrentId
        return data.copy(
            tracks = tracks,
            playlists = playlists,
            positions = positions,
            lastQueueIds = data.lastQueueIds.map { idRemap[it] ?: it }.distinct(),
            lastCurrentId = lastCurrentId,
        )
    }

    /** Duplicate row folds into the canonical one; nothing user-set is lost. */
    private fun foldDuplicate(canonical: Track, duplicate: Track): Track =
        canonical.copy(
            title = canonical.title.ifBlank { duplicate.title },
            artist = canonical.artist.ifBlank { duplicate.artist },
            album = canonical.album.ifBlank { duplicate.album },
            durationMs = if (canonical.durationMs > 0L) canonical.durationMs else duplicate.durationMs,
            fileSizeBytes = if (canonical.fileSizeBytes > 0L) {
                canonical.fileSizeBytes
            } else {
                duplicate.fileSizeBytes
            },
            addedAt = listOf(canonical.addedAt, duplicate.addedAt)
                .filter { it > 0L }.minOrNull() ?: 0L,
            favorite = canonical.favorite || duplicate.favorite,
            contentUri = canonical.contentUri.ifBlank { duplicate.contentUri },
            fileName = canonical.fileName.ifBlank { duplicate.fileName },
        )

    /**
     * Manual-cleanup deletion guard: only rows verified gone AND under
     * a currently mounted volume may be removed. Without the mounted
     * check, cleaning up with the SD card unmounted would wipe every
     * track on it — the rescan path already guards this (DECISIONS
     * (bb)); cleanup must too.
     */
    fun deletableMissing(
        tracks: List<Track>,
        goneIds: Set<String>,
        mountedRoots: List<String>,
    ): Set<String> {
        if (mountedRoots.isEmpty()) return emptySet()
        return tracks
            .filter { it.id in goneIds }
            .filter { track -> mountedRoots.any { MediaPaths.isUnder(track.path, it) } }
            .map { it.id }
            .toSet()
    }
}
