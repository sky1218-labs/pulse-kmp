package dev.pulse.kmp.data

/**
 * Pure library merge for a folder rescan. Android file listing stays in
 * [Scanner]; this only decides which tracks and playlist rows survive.
 */
object ScanMerge {

    data class Merged(val tracks: List<Track>, val playlists: List<Playlist>)

    fun merge(
        existingTracks: List<Track>,
        existingPlaylists: List<Playlist>,
        found: List<Track>,
        successfulFolders: List<String>,
        now: Long,
    ): Merged {
        val existingByPath = existingTracks.associateBy { MediaPaths.canonicalize(it.path) }
        val foundByPath = LinkedHashMap<String, Track>()
        for (fresh in found) {
            val path = MediaPaths.canonicalize(fresh.path)
            if (path.isEmpty()) continue
            val old = existingByPath[path]
            val previous = foundByPath[path]
            val adopted = when {
                old != null -> fresh.copy(
                    id = old.id,
                    path = path,
                    addedAt = if (old.addedAt > 0L) old.addedAt else fresh.addedAt,
                    favorite = old.favorite,
                )
                previous != null -> fresh.copy(
                    id = previous.id,
                    path = path,
                    addedAt = previous.addedAt,
                    favorite = previous.favorite,
                )
                else -> fresh.copy(path = path)
            }
            foundByPath[path] = preferMetadata(previous, adopted)
        }

        val foundPaths = foundByPath.keys
        val keptOutside = existingTracks.mapNotNull { old ->
            val path = MediaPaths.canonicalize(old.path)
            if (path in foundPaths) return@mapNotNull null
            if (successfulFolders.any { MediaPaths.isUnder(path, it) }) return@mapNotNull null
            old.copy(path = path)
        }
        val tracks = (keptOutside + foundByPath.values).distinctBy { it.id }
        val liveIds = tracks.map { it.id }.toSet()
        val pruned = existingPlaylists.map { playlist ->
            val ids = playlist.trackIds.filter { it in liveIds }.distinct()
            if (ids == playlist.trackIds) playlist else playlist.copy(trackIds = ids)
        }
        return Merged(tracks, ensureFolderPlaylists(pruned, foundByPath.values.toList(), now))
    }

    /** Keep a duration/title already read for this path when the later row has none. */
    private fun preferMetadata(previous: Track?, adopted: Track): Track {
        if (previous == null) return adopted
        return adopted.copy(
            title = adopted.title.ifBlank { previous.title },
            artist = adopted.artist.ifBlank { previous.artist },
            album = adopted.album.ifBlank { previous.album },
            durationMs = if (adopted.durationMs > 0L) adopted.durationMs else previous.durationMs,
            fileSizeBytes = if (adopted.fileSizeBytes > 0L) adopted.fileSizeBytes else previous.fileSizeBytes,
        )
    }

    /**
     * One playlist per parent folder, matched by name. Re-scanning adds
     * only ids that are not already in that playlist.
     */
    fun ensureFolderPlaylists(playlists: List<Playlist>, tracks: List<Track>, now: Long): List<Playlist> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (track in tracks) {
            val name = parentFolderName(track.path) ?: continue
            groups.getOrPut(name) { mutableListOf() }.add(track.id)
        }
        var out = playlists
        for ((name, ids) in groups) {
            val unique = ids.distinct()
            if (name.isBlank() || unique.isEmpty()) continue
            val idx = out.indexOfFirst { it.name == name }
            if (idx < 0) {
                out = out + Playlist(
                    id = "p_${now}_${name.hashCode()}",
                    name = name,
                    trackIds = unique,
                    createdAt = now,
                    updatedAt = now,
                )
            } else {
                val existing = out[idx]
                val missing = unique.filter { it !in existing.trackIds }
                if (missing.isNotEmpty()) {
                    out = out.mapIndexed { i, playlist ->
                        if (i == idx) playlist.copy(trackIds = playlist.trackIds + missing, updatedAt = now) else playlist
                    }
                }
            }
        }
        return out
    }

    fun parentFolderName(path: String): String? {
        val parts = MediaPaths.canonicalize(path).split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        return parts[parts.size - 2]
    }
}
