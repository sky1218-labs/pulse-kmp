package dev.pulse.kmp.data

/** Pure library merge for a rescan: decides which tracks/playlist rows survive. */
object ScanMerge {

    data class Merged(
        val tracks: List<Track>,
        val playlists: List<Playlist>,
        val deletedFolderPaths: List<String> = emptyList(),
        /** Existing ids that did not survive, for orphan-reference cleanup. */
        val removedIds: Set<String> = emptySet(),
        /** Duplicate-row id -> canonical id, so references can follow. */
        val idRemap: Map<String, String> = emptyMap(),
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
                byPath != null -> {
                    if (old.id != byPath.id) idRemap[old.id] = byPath.id
                    // Folding a duplicate must not lose its favourite
                    // or earlier addedAt (same rule as load normalize).
                    val folded = byPath.copy(
                        favorite = byPath.favorite || old.favorite,
                        addedAt = listOf(byPath.addedAt, old.addedAt)
                            .filter { it > 0L }.minOrNull() ?: 0L,
                    )
                    if (folded != byPath) {
                        seenPaths[path] = folded
                        val index = canonicalExisting.indexOfFirst { it.id == byPath.id }
                        if (index >= 0) canonicalExisting[index] = folded
                    }
                }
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
        // Rename matching is indexed by file shape (size+duration+extension)
        // instead of rescanning both lists per unmatched row.
        val foundShapeCounts = found.groupingBy { shapeKey(it) }.eachCount()
        val existingByShape = canonicalExisting.groupBy { shapeKey(it) }
        val foundByKey = LinkedHashMap<String, Track>()
        // contentUri -> foundByKey key, so duplicate fresh rows are found
        // in O(1) instead of scanning every already-merged row.
        val foundKeyByContentUri = mutableMapOf<String, String>()
        val usedIds = mutableSetOf<String>()
        for (fresh in found) {
            val path = MediaPaths.canonicalize(fresh.path)
            if (path.isEmpty()) continue
            // Path first; contentUri second so a moved file updates its path
            // in place instead of duplicating (identity/favourite/position kept).
            val old = existingByPath[path]
                ?: fresh.contentUri.takeIf { it.isNotBlank() }?.let { existingByContentUri[it] }
                ?: existingById[fresh.id]
                ?: renamedIdentity(fresh, existingByShape, claimedExistingIds, foundPaths, foundShapeCounts)
            val previousKey = when {
                path in foundByKey -> path
                fresh.contentUri.isNotBlank() -> foundKeyByContentUri[fresh.contentUri]
                else -> null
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
                if (previous.contentUri.isNotBlank() &&
                    foundKeyByContentUri[previous.contentUri] == previousKey
                ) {
                    foundKeyByContentUri.remove(previous.contentUri)
                    // A later duplicate with the same contentUri (inherited
                    // metadata) becomes the indexed row, as the old scan
                    // would have found it next.
                    foundByKey.entries.firstOrNull { it.value.contentUri == previous.contentUri }
                        ?.let { foundKeyByContentUri[previous.contentUri] = it.key }
                }
            } else if (adopted.id in usedIds) {
                adopted = adopted.copy(id = uniqueId(adopted.id, path, usedIds))
            }
            usedIds += adopted.id
            foundByKey[path] = adopted
            if (adopted.contentUri.isNotBlank() && adopted.contentUri !in foundKeyByContentUri) {
                foundKeyByContentUri[adopted.contentUri] = path
            }
        }

        // Successful-folder membership via ancestor lookup instead of
        // canonicalizing every folder for every kept row. Mirrors
        // MediaPaths.isUnder: blank folders match nothing, "/" matches
        // every absolute path, otherwise the folder must be the path
        // itself or one of its ancestor directories.
        val successfulFolderSet = successfulFolders
            .map { MediaPaths.canonicalize(it).trimEnd('/') }
            .filter { it.isNotEmpty() }
            .toSet()
        val rootSuccessful = successfulFolders.any { it.trim() == "/" }
        fun underSuccessfulFolder(path: String): Boolean {
            if (rootSuccessful && path.startsWith("/")) return true
            var candidate: String? = path
            while (candidate != null) {
                if (candidate in successfulFolderSet) return true
                val slash = candidate.lastIndexOf('/')
                candidate = if (slash > 0) candidate.substring(0, slash) else null
            }
            return false
        }

        val keptOutside = canonicalExisting.mapNotNull { old ->
            if (old.id in claimedExistingIds) return@mapNotNull null
            if (old.path in foundByKey.keys) return@mapNotNull null
            if (underSuccessfulFolder(old.path)) return@mapNotNull null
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
        val removedIds = existingTracks.map { it.id }.toSet() - liveIds - idRemap.keys
        return Merged(
            tracks,
            ensureFolderPlaylists(pruned, tracks, now, deletedFolderPaths),
            deletedFolderPaths,
            removedIds,
            idRemap.toMap(),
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
     * contentUri, new id); without this a rescan keeps the old row as a
     * duplicate under the old name, or deletes its identity outright
     * (docs/DECISIONS.md (ap)/(bb)). Match
     * only an unambiguous identity: same size + duration + extension, the
     * old path absent from this scan, exactly one candidate on each side,
     * and metadata that agrees (same tag title, or both titles derived
     * from their file names with the same artist/album). Anything weaker
     * could fold two different songs into one and lose a favourite/position.
     */
    /** Rename-match shape: same size + duration + extension. */
    private fun shapeKey(track: Track): Triple<Long, Long, String> = Triple(
        track.fileSizeBytes,
        track.durationMs,
        track.path.substringAfterLast('.', "").lowercase(),
    )

    private fun renamedIdentity(
        fresh: Track,
        existingByShape: Map<Triple<Long, Long, String>, List<Track>>,
        claimedIds: Set<String>,
        foundPaths: Set<String>,
        foundShapeCounts: Map<Triple<Long, Long, String>, Int>,
    ): Track? {
        if (fresh.fileSizeBytes <= 0L || fresh.durationMs <= 0L) return null
        // Two fresh rows with the same shape: which one is the rename is
        // unknowable, so merge neither.
        if (foundShapeCounts[shapeKey(fresh)] != 1) return null
        val candidates = existingByShape[shapeKey(fresh)].orEmpty().filter { old ->
            old.id !in claimedIds && old.path !in foundPaths && metadataAgrees(old, fresh)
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
        val out = playlists.toMutableList()
        // Indexes so each folder is O(its own tracks), not O(all playlists):
        // first marked playlist per folder, unmarked playlists by name,
        // and the used-id set (maintained as playlists are appended).
        val indexByFolder = mutableMapOf<String, Int>()
        val unmarkedByName = mutableMapOf<String, MutableList<Int>>()
        val usedPlaylistIds = mutableSetOf<String>()
        out.forEachIndexed { i, p ->
            usedPlaylistIds += p.id
            if (p.folderPath.isNotBlank()) {
                if (p.folderPath !in indexByFolder) indexByFolder[p.folderPath] = i
            } else {
                unmarkedByName.getOrPut(p.name) { mutableListOf() } += i
            }
        }
        for ((folder, ids) in groups) {
            val unique = ids.distinct()
            if (unique.isEmpty()) continue
            val name = folder.substringAfterLast('/')
            if (name.isBlank()) continue
            var idx = indexByFolder[folder] ?: -1
            if (idx < 0) {
                // Legacy folder playlists predate the marker: adopt an unmarked
                // same-name playlist only when every row already belongs to
                // this folder (a user playlist with outside tracks is left alone).
                val uniqueSet = unique.toSet()
                val legacyIdx = unmarkedByName[name]?.firstOrNull { i ->
                    val p = out[i]
                    p.folderPath.isBlank() && p.trackIds.isNotEmpty() &&
                        p.trackIds.all { it in uniqueSet }
                } ?: -1
                if (legacyIdx >= 0) {
                    out[legacyIdx] = out[legacyIdx].copy(folderPath = folder)
                    indexByFolder[folder] = legacyIdx
                    idx = legacyIdx
                }
            }
            if (idx < 0) {
                if (folder in deletedFolderPaths) continue
                var playlistId = "p_${now}_${folder.hashCode()}"
                var suffix = 2
                while (playlistId in usedPlaylistIds) {
                    playlistId = "p_${now}_${folder.hashCode()}_$suffix"
                    suffix++
                }
                usedPlaylistIds += playlistId
                indexByFolder[folder] = out.size
                out += Playlist(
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
                val uniqueSet = unique.toSet()
                val existingSet = existing.trackIds.toSet()
                val kept = existing.trackIds.filter { it in uniqueSet }
                val missing = unique.filter { it !in existingSet }
                val nextIds = kept + missing
                if (nextIds != existing.trackIds) {
                    out[idx] = existing.copy(trackIds = nextIds, updatedAt = now)
                }
            }
        }
        // Marked playlists whose folder no longer holds library tracks empty
        // out (departed tracks leave) instead of keeping stale rows.
        for (i in out.indices) {
            val playlist = out[i]
            if (playlist.folderPath.isNotBlank() &&
                playlist.folderPath !in groups.keys &&
                playlist.trackIds.isNotEmpty()
            ) {
                out[i] = playlist.copy(trackIds = emptyList(), updatedAt = now)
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
