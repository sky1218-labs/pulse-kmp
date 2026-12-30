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
        nowMs: Long,
        deletedFolderPaths: List<String> = emptyList(),
    ): Merged {
        // First row per path/id is canonical; duplicates fold into it
        // and references remap, so nothing is silently dropped.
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
                    // Folding must not lose favorite or earlier addedAt.
                    val folded = byPath.copy(
                        favorite = byPath.favorite || old.favorite,
                        addedAt = earliestPositiveTimestamp(byPath.addedAt, old.addedAt) ?: 0L,
                    )
                    if (folded != byPath) {
                        seenPaths[path] = folded
                        val index = canonicalExisting.indexOfFirst { it.id == byPath.id }
                        if (index >= 0) canonicalExisting[index] = folded
                    }
                }
                old.id in seenIds -> {
                    // Same id, different path: keep both, rename the later row.
                    val renamed = old.copy(id = uniqueDuplicateId(old.id, path, seenIds), path = path)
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
        // Rename matching indexed by file shape, not rescanned per row.
        val foundShapeCounts = found.groupingBy { shapeKey(it) }.eachCount()
        val existingByShape = canonicalExisting.groupBy { shapeKey(it) }
        val foundByKey = LinkedHashMap<String, Track>()
        // contentUri -> foundByKey key, for O(1) duplicate lookup.
        val foundKeyByContentUri = mutableMapOf<String, String>()
        val usedIds = mutableSetOf<String>()
        for (fresh in found) {
            val path = MediaPaths.canonicalize(fresh.path)
            if (path.isEmpty()) continue
            // Path first, contentUri second: a moved file updates in
            // place, keeping identity/favorite/position.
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
                    // A later duplicate with the same contentUri becomes
                    // the indexed row.
                    foundByKey.entries.firstOrNull { it.value.contentUri == previous.contentUri }
                        ?.let { foundKeyByContentUri[previous.contentUri] = it.key }
                }
            } else if (adopted.id in usedIds) {
                adopted = adopted.copy(id = uniqueDuplicateId(adopted.id, path, usedIds))
            }
            usedIds += adopted.id
            foundByKey[path] = adopted
            if (adopted.contentUri.isNotBlank() && adopted.contentUri !in foundKeyByContentUri) {
                foundKeyByContentUri[adopted.contentUri] = path
            }
        }

        // Successful-folder membership via ancestor lookup, mirroring
        // MediaPaths.isUnder (blank matches nothing, "/" matches all).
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
                old.copy(id = uniqueDuplicateId(old.id, old.path, usedIds)).also { usedIds += it.id }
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
            ensureFolderPlaylists(pruned, tracks, nowMs, deletedFolderPaths),
            deletedFolderPaths,
            removedIds,
            idRemap.toMap(),
        )
    }

    /** Rename-match shape: same size + duration + extension. */
    private fun shapeKey(track: Track): Triple<Long, Long, String> = Triple(
        track.fileSizeBytes,
        track.durationMs,
        track.path.substringAfterLast('.', "").lowercase(),
    )

    /**
     * A rename can hand the file a new MediaStore row (new path/URI/id);
     * match only an unambiguous identity — same shape, old path absent,
     * exactly one candidate per side, agreeing metadata — or two songs
     * could fold into one (DECISIONS (ap)/(bb)).
     */
    private fun renamedIdentity(
        fresh: Track,
        existingByShape: Map<Triple<Long, Long, String>, List<Track>>,
        claimedIds: Set<String>,
        foundPaths: Set<String>,
        foundShapeCounts: Map<Triple<Long, Long, String>, Int>,
    ): Track? {
        if (fresh.fileSizeBytes <= 0L || fresh.durationMs <= 0L) return null
        // Two fresh rows with the same shape: merge neither.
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

    /** Keep known metadata when the fresher row has blanks. */
    private fun preferMetadata(previous: Track?, adopted: Track): Track {
        if (previous == null) return adopted
        // A title that was just the old file name follows the rename;
        // MediaStore TITLE itself does not (DECISIONS (ap)).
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
     * One auto playlist per parent folder, identified by
     * [Playlist.folderPath] (never name alone); departed tracks leave
     * and user-deleted ones ([deletedFolderPaths]) are not recreated.
     */
    private fun ensureFolderPlaylists(
        playlists: List<Playlist>,
        tracks: List<Track>,
        nowMs: Long,
        deletedFolderPaths: List<String> = emptyList(),
    ): List<Playlist> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (track in tracks) {
            val folder = parentFolderPath(track.path) ?: continue
            groups.getOrPut(folder) { mutableListOf() }.add(track.id)
        }
        val out = playlists.toMutableList()
        // Indexes so each folder is O(its own tracks), not O(all playlists).
        val indexByFolder = mutableMapOf<String, Int>()
        val unmarkedByName = mutableMapOf<String, MutableList<Int>>()
        val usedPlaylistIds = mutableSetOf<String>()
        out.forEachIndexed { index, playlist ->
            usedPlaylistIds += playlist.id
            if (playlist.folderPath.isNotBlank()) {
                if (playlist.folderPath !in indexByFolder) {
                    indexByFolder[playlist.folderPath] = index
                }
            } else {
                unmarkedByName.getOrPut(playlist.name) { mutableListOf() } += index
            }
        }
        for ((folder, trackIds) in groups) {
            val unique = trackIds.distinct()
            if (unique.isEmpty()) continue
            val name = folder.substringAfterLast('/')
            if (name.isBlank()) continue
            var index = indexByFolder[folder] ?: -1
            if (index < 0) {
                // Legacy playlists predate the marker: adopt an unmarked
                // same-name one only if every row belongs to this folder.
                val uniqueSet = unique.toSet()
                val legacyIndex = unmarkedByName[name]?.firstOrNull { candidateIndex ->
                    val candidate = out[candidateIndex]
                    candidate.folderPath.isBlank() && candidate.trackIds.isNotEmpty() &&
                        candidate.trackIds.all { it in uniqueSet }
                } ?: -1
                if (legacyIndex >= 0) {
                    out[legacyIndex] = out[legacyIndex].copy(folderPath = folder)
                    indexByFolder[folder] = legacyIndex
                    index = legacyIndex
                }
            }
            if (index < 0) {
                if (folder in deletedFolderPaths) continue
                var playlistId = "p_${nowMs}_${folder.hashCode()}"
                var suffix = 2
                while (playlistId in usedPlaylistIds) {
                    playlistId = "p_${nowMs}_${folder.hashCode()}_$suffix"
                    suffix++
                }
                usedPlaylistIds += playlistId
                indexByFolder[folder] = out.size
                out += Playlist(
                    id = playlistId,
                    name = name,
                    trackIds = unique,
                    createdAt = nowMs,
                    updatedAt = nowMs,
                    folderPath = folder,
                )
            } else {
                val existing = out[index]
                // Preserve existing order for tracks still here, append new
                // ones, drop departed ones. A user rename is respected.
                val uniqueSet = unique.toSet()
                val existingSet = existing.trackIds.toSet()
                val kept = existing.trackIds.filter { it in uniqueSet }
                val missing = unique.filter { it !in existingSet }
                val nextIds = kept + missing
                if (nextIds != existing.trackIds) {
                    out[index] = existing.copy(trackIds = nextIds, updatedAt = nowMs)
                }
            }
        }
        // Marked playlists whose folder is now empty drop stale rows.
        for (index in out.indices) {
            val playlist = out[index]
            if (playlist.folderPath.isNotBlank() &&
                playlist.folderPath !in groups.keys &&
                playlist.trackIds.isNotEmpty()
            ) {
                out[index] = playlist.copy(trackIds = emptyList(), updatedAt = nowMs)
            }
        }
        return out
    }

    private fun parentFolderPath(path: String): String? {
        val canonical = MediaPaths.canonicalize(path)
        val slash = canonical.lastIndexOf('/')
        if (slash <= 0) return null
        return canonical.substring(0, slash)
    }
}
