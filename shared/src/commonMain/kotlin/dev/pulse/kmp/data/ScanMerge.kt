package dev.pulse.kmp.data

/** Pure library merge for a rescan: decides which tracks/playlist rows survive. */
object ScanMerge {

    data class Merged(
        val tracks: List<Track>,
        val playlists: List<Playlist>,
        val deletedFolderPaths: List<String> = emptyList(),
    )

    fun merge(
        existingTracks: List<Track>,
        existingPlaylists: List<Playlist>,
        found: List<Track>,
        successfulFolders: List<String>,
        now: Long,
        deletedFolderPaths: List<String> = emptyList(),
    ): Merged {
        // Duplicate existing rows: first row per path/id is canonical; later
        // duplicates fold into it and playlist references are remapped, so a
        // corrupt duplicate never silently drops a track or its references.
        val idRemap = mutableMapOf<String, String>()
        val canonicalExisting = mutableListOf<Track>()
        val seenPaths = mutableMapOf<String, Track>()
        val seenIds = mutableSetOf<String>()
        for (old in existingTracks) {
            val path = MediaPaths.canonicalize(old.path)
            if (path.isEmpty()) continue
            val byPath = seenPaths[path]
            when {
                byPath != null -> if (old.id != byPath.id) idRemap[old.id] = byPath.id
                old.id in seenIds -> {
                    // Same id, different path: keep both, rename the later row.
                    val renamed = old.copy(id = uniqueId(old.id, path, seenIds), path = path)
                    canonicalExisting += renamed
                    seenPaths[path] = renamed
                    seenIds += renamed.id
                }
                else -> {
                    val canonical = old.copy(path = path)
                    canonicalExisting += canonical
                    seenPaths[path] = canonical
                    seenIds += old.id
                }
            }
        }
        val existingByPath = canonicalExisting.associateBy { it.path }
        val existingByContentUri = canonicalExisting
            .filter { it.contentUri.isNotBlank() }
            .associateBy { it.contentUri }
        val existingById = canonicalExisting.associateBy { it.id }

        val claimedExistingIds = mutableSetOf<String>()
        val foundPaths = found.map { MediaPaths.canonicalize(it.path) }.toSet()
        val foundByKey = LinkedHashMap<String, Track>()
        val usedIds = mutableSetOf<String>()
        for (fresh in found) {
            val path = MediaPaths.canonicalize(fresh.path)
            if (path.isEmpty()) continue
            // Path first; contentUri second so a moved file updates its path
            // in place instead of duplicating (identity/favourite/position kept).
            val old = existingByPath[path]
                ?: fresh.contentUri.takeIf { it.isNotBlank() }?.let { existingByContentUri[it] }
                ?: existingById[fresh.id]
                ?: renamedIdentity(fresh, canonicalExisting, claimedExistingIds, foundPaths, found)
            val previousKey = foundByKey.keys.firstOrNull { key ->
                val prev = foundByKey[key]!!
                prev.path == path ||
                    (fresh.contentUri.isNotBlank() && prev.contentUri == fresh.contentUri)
            }
            val previous = previousKey?.let { foundByKey[it] }
            val base = old ?: previous
            var adopted = fresh.copy(
                id = base?.id ?: fresh.id,
                path = path,
                addedAt = when {
                    base != null && base.addedAt > 0L -> base.addedAt
                    else -> fresh.addedAt
                },
                favorite = base?.favorite ?: fresh.favorite,
            )
            // Blank fresh metadata never erases what was already known.
            adopted = preferMetadata(base, adopted)
            if (old != null) claimedExistingIds += old.id
            if (previous != null && previousKey != null) {
                foundByKey.remove(previousKey)
            } else if (adopted.id in usedIds) {
                adopted = adopted.copy(id = uniqueId(adopted.id, path, usedIds))
            }
            usedIds += adopted.id
            foundByKey[path] = adopted
        }

        val keptOutside = canonicalExisting.mapNotNull { old ->
            if (old.id in claimedExistingIds) return@mapNotNull null
            if (old.path in foundByKey.keys) return@mapNotNull null
            if (successfulFolders.any { MediaPaths.isUnder(old.path, it) }) return@mapNotNull null
            if (old.id in usedIds) {
                old.copy(id = uniqueId(old.id, old.path, usedIds)).also { usedIds += it.id }
            } else {
                usedIds += old.id
                old
            }
        }
        val tracks = keptOutside + foundByKey.values
        val liveIds = tracks.map { it.id }.toSet()
        val pruned = existingPlaylists.map { playlist ->
            val ids = playlist.trackIds
                .map { idRemap[it] ?: it }
                .filter { it in liveIds }
                .distinct()
            if (ids == playlist.trackIds) playlist else playlist.copy(trackIds = ids)
        }
        return Merged(
            tracks,
            ensureFolderPlaylists(pruned, tracks, now, deletedFolderPaths),
            deletedFolderPaths,
        )
    }

    private fun uniqueId(id: String, path: String, used: Set<String>): String {
        var candidate = id + "_dup_" + path.hashCode().toString(16)
        var suffix = 2
        while (candidate in used) {
            candidate = id + "_dup_" + path.hashCode().toString(16) + "_" + suffix
            suffix++
        }
        return candidate
    }

    /**
     * A rename can hand the file a brand-new MediaStore row (new path, new
     * contentUri, new id); without this the add-only auto-scan keeps the old
     * row as a duplicate under the old name (docs/DECISIONS.md (ap)). Match
     * only an unambiguous identity: same size + duration + extension, the
     * old path absent from this scan, exactly one candidate on each side,
     * and metadata that agrees (same tag title, or both titles derived
     * from their file names with the same artist/album). Anything weaker
     * could fold two different songs into one and lose a favourite/position.
     */
    private fun renamedIdentity(
        fresh: Track,
        existing: List<Track>,
        claimedIds: Set<String>,
        foundPaths: Set<String>,
        found: List<Track>,
    ): Track? {
        if (fresh.fileSizeBytes <= 0L || fresh.durationMs <= 0L) return null
        fun sameFileShape(a: Track, b: Track): Boolean =
            a.fileSizeBytes == b.fileSizeBytes && a.durationMs == b.durationMs &&
                a.path.substringAfterLast('.', "").lowercase() ==
                b.path.substringAfterLast('.', "").lowercase()
        // Two fresh rows with the same shape: which one is the rename is
        // unknowable, so merge neither.
        if (found.count { sameFileShape(it, fresh) } != 1) return null
        val candidates = existing.filter { old ->
            old.id !in claimedIds && old.path !in foundPaths && sameFileShape(old, fresh) &&
                metadataAgrees(old, fresh)
        }
        return candidates.singleOrNull()
    }

    private fun metadataAgrees(old: Track, fresh: Track): Boolean {
        if (fresh.title.isNotBlank() && fresh.title.equals(old.title, ignoreCase = true)) return true
        val bothDerived = old.title == Track.fileNameStem(old.fileName.ifBlank { old.path }) &&
            fresh.title == Track.fileNameStem(fresh.fileName.ifBlank { fresh.path })
        return bothDerived && old.artist == fresh.artist && old.album == fresh.album
    }

    /** Keep known metadata when the fresher row has blanks (incl. contentUri). */
    private fun preferMetadata(previous: Track?, adopted: Track): Track {
        if (previous == null) return adopted
        // A title that was just the old file name follows the rename;
        // MediaStore TITLE itself does not (docs/DECISIONS.md (ap)).
        val oldStem = Track.fileNameStem(previous.fileName.ifBlank { previous.path })
        val newStem = Track.fileNameStem(adopted.fileName.ifBlank { adopted.path })
        val title = when {
            adopted.title.isBlank() -> previous.title
            adopted.title == oldStem && newStem.isNotBlank() -> newStem
            else -> adopted.title
        }
        return adopted.copy(
            title = title,
            fileName = adopted.fileName.ifBlank { previous.fileName },
            artist = adopted.artist.ifBlank { previous.artist },
            album = adopted.album.ifBlank { previous.album },
            durationMs = if (adopted.durationMs > 0L) adopted.durationMs else previous.durationMs,
            fileSizeBytes = if (adopted.fileSizeBytes > 0L) adopted.fileSizeBytes else previous.fileSizeBytes,
            contentUri = adopted.contentUri.ifBlank { previous.contentUri },
        )
    }

    /**
     * One auto playlist per parent folder, identified by [Playlist.folderPath]
     * (never by name alone): a user playlist that happens to share the folder
     * name is not adopted, two folders with the same leaf name stay separate,
     * departed tracks leave, and user-deleted folder playlists (tombstoned in
     * [deletedFolderPaths]) are not recreated.
     */
    fun ensureFolderPlaylists(
        playlists: List<Playlist>,
        tracks: List<Track>,
        now: Long,
        deletedFolderPaths: List<String> = emptyList(),
    ): List<Playlist> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (track in tracks) {
            val folder = parentFolderPath(track.path) ?: continue
            groups.getOrPut(folder) { mutableListOf() }.add(track.id)
        }
        var out = playlists
        for ((folder, ids) in groups) {
            val unique = ids.distinct()
            if (unique.isEmpty()) continue
            val name = folder.substringAfterLast('/')
            if (name.isBlank()) continue
            var idx = out.indexOfFirst { it.folderPath == folder }
            if (idx < 0) {
                // Legacy folder playlists predate the marker: adopt an unmarked
                // same-name playlist only when every row already belongs to
                // this folder (a user playlist with outside tracks is left alone).
                val legacyIdx = out.indexOfFirst { p ->
                    p.folderPath.isBlank() && p.name == name &&
                        p.trackIds.isNotEmpty() && p.trackIds.all { it in unique }
                }
                if (legacyIdx >= 0) {
                    out = out.mapIndexed { i, p ->
                        if (i == legacyIdx) p.copy(folderPath = folder) else p
                    }
                    idx = legacyIdx
                }
            }
            if (idx < 0) {
                if (folder in deletedFolderPaths) continue
                val usedPlaylistIds = out.map { it.id }.toSet()
                var playlistId = "p_${now}_${folder.hashCode()}"
                var suffix = 2
                while (playlistId in usedPlaylistIds) {
                    playlistId = "p_${now}_${folder.hashCode()}_$suffix"
                    suffix++
                }
                out = out + Playlist(
                    id = playlistId,
                    name = name,
                    trackIds = unique,
                    createdAt = now,
                    updatedAt = now,
                    folderPath = folder,
                )
            } else {
                val existing = out[idx]
                // Preserve existing order for tracks still here, append new
                // ones, drop departed ones. A user rename is respected.
                val kept = existing.trackIds.filter { it in unique }
                val missing = unique.filter { it !in existing.trackIds }
                val nextIds = kept + missing
                if (nextIds != existing.trackIds) {
                    out = out.mapIndexed { i, playlist ->
                        if (i == idx) playlist.copy(trackIds = nextIds, updatedAt = now) else playlist
                    }
                }
            }
        }
        // Marked playlists whose folder no longer holds library tracks empty
        // out (departed tracks leave) instead of keeping stale rows.
        out = out.map { playlist ->
            if (playlist.folderPath.isNotBlank() &&
                playlist.folderPath !in groups.keys &&
                playlist.trackIds.isNotEmpty()
            ) {
                playlist.copy(trackIds = emptyList(), updatedAt = now)
            } else {
                playlist
            }
        }
        return out
    }

    fun parentFolderPath(path: String): String? {
        val canonical = MediaPaths.canonicalize(path)
        val slash = canonical.lastIndexOf('/')
        if (slash <= 0) return null
        return canonical.substring(0, slash)
    }

    fun parentFolderName(path: String): String? =
        parentFolderPath(path)?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}
