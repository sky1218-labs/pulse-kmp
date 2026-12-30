package dev.pulse.kmp.data

/**
 * Load-time normalization of persisted library data: duplicate ids in a
 * corrupt or hand-edited library.json would crash keyed lazy lists, so
 * duplicates fold into the first (canonical) row here, mirroring the
 * rescan merge ([ScanMerge]).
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
                    // id instead of dropping a track or crashing a list.
                    val renamed = track.copy(id = uniqueDuplicateId(track.id, path, usedIds))
                    indexByPath[path] = tracks.size
                    tracks += renamed
                    usedIds += renamed.id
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
            val trackIds = raw.trackIds.map { idRemap[it] ?: it }.distinct()
            val existingIndex = playlistIndexById[raw.id]
            if (existingIndex == null) {
                playlistIndexById[raw.id] = playlists.size
                playlists += raw.copy(trackIds = trackIds)
            } else {
                val canonical = playlists[existingIndex]
                playlists[existingIndex] = canonical.copy(
                    trackIds = (canonical.trackIds + trackIds).distinct(),
                    createdAt = earliestPositiveTimestamp(canonical.createdAt, raw.createdAt)
                        ?: canonical.createdAt,
                    updatedAt = maxOf(canonical.updatedAt, raw.updatedAt),
                    folderPath = canonical.folderPath.ifBlank { raw.folderPath },
                )
            }
        }

        val positions = mutableMapOf<String, Long>()
        for ((id, positionMs) in data.positions) {
            if (positionMs <= 0L) continue
            val canonicalId = idRemap[id] ?: id
            val keptPositionMs =
                ResumeLogic.remapPositionValue(positionMs, positions[canonicalId])
            if (keptPositionMs != null) positions[canonicalId] = keptPositionMs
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
            addedAt = earliestPositiveTimestamp(canonical.addedAt, duplicate.addedAt) ?: 0L,
            favorite = canonical.favorite || duplicate.favorite,
            contentUri = canonical.contentUri.ifBlank { duplicate.contentUri },
            fileName = canonical.fileName.ifBlank { duplicate.fileName },
        )

    /**
     * Manual-cleanup deletion guard: only verified-gone rows under a
     * mounted volume may be removed, else cleanup with the SD card
     * unmounted would wipe its tracks (DECISIONS (bb)).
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

/** Unique id for a same-id/different-path duplicate row. Shared with [ScanMerge]. */
internal fun uniqueDuplicateId(id: String, path: String, usedIds: Set<String>): String {
    val base = id + "_dup_" + path.hashCode().toString(16)
    var candidate = base
    var suffix = 2
    while (candidate in usedIds) {
        candidate = base + "_" + suffix
        suffix++
    }
    return candidate
}

/** Earliest known (positive) timestamp, or null when none is known. */
internal fun earliestPositiveTimestamp(vararg timestamps: Long): Long? =
    timestamps.filter { it > 0L }.minOrNull()
