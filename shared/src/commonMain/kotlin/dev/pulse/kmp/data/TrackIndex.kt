package dev.pulse.kmp.data

/**
 * Precomputed search/sort index over one track list. Building it costs
 * one pass over the tracks; after that each query is a linear scan of
 * pre-folded haystacks and each sort order is computed once and
 * cached, instead of re-folding six fields per track per keystroke
 * and re-deriving display titles inside every sort comparison on the
 * main thread.
 *
 * Semantics mirror [TrackSearch.filter] + [SortTracks.sort] exactly:
 * keywords are whitespace-split, so none can contain the '\n' field
 * separator, which makes "any field contains keyword" equivalent to
 * "haystack contains keyword". Sorting the full list once and then
 * filtering gives the same order as filtering then stable-sorting.
 */
class TrackIndex(tracks: List<Track>) {

    private class Entry(
        val track: Track,
        val haystack: String,
        val titleKey: String,
        val artistKey: String,
        val albumKey: String,
        val fileNameKey: String,
    )

    private val entries: List<Entry> = tracks.map { track ->
        Entry(
            track = track,
            haystack = listOf(
                track.title,
                track.displayTitle,
                track.artist,
                track.album,
                track.fileName,
                track.path.substringAfterLast('/'),
            ).joinToString("\n") { ChineseFold.fold(it.lowercase()) },
            titleKey = track.displayTitle.lowercase(),
            artistKey = track.artist.lowercase(),
            albumKey = track.album.lowercase(),
            fileNameKey = baseName(track).lowercase(),
        )
    }

    private val sortedCache = mutableMapOf<Pair<String, String>, List<Entry>>()

    fun visible(
        query: String,
        favOnly: Boolean,
        sortKey: String,
        sortDir: String,
    ): List<Track> {
        val keywords = TrackSearch.keywords(query)
        return sorted(sortKey, sortDir)
            .filter { entry ->
                (!favOnly || entry.track.favorite) &&
                    keywords.all { it in entry.haystack }
            }
            .map { it.track }
    }

    private fun sorted(sortKey: String, sortDir: String): List<Entry> =
        sortedCache.getOrPut(sortKey to sortDir) {
            val byTitle = Comparator<Entry> { x, y ->
                val c = SortTracks.naturalCompare(x.titleKey, y.titleKey)
                if (c != 0) c else SortTracks.naturalCompare(x.artistKey, y.artistKey)
            }
            val primary: Comparator<Entry> = when (sortKey) {
                "artist" -> Comparator { x, y ->
                    val c = SortTracks.naturalCompare(x.artistKey, y.artistKey)
                    if (c != 0) c else {
                        val a = SortTracks.naturalCompare(x.albumKey, y.albumKey)
                        if (a != 0) a else byTitle.compare(x, y)
                    }
                }
                "album" -> Comparator { x, y ->
                    val c = SortTracks.naturalCompare(x.albumKey, y.albumKey)
                    if (c != 0) c else byTitle.compare(x, y)
                }
                "dateAdded" -> Comparator { x, y ->
                    val c = x.track.addedAt.compareTo(y.track.addedAt)
                    if (c != 0) c else byTitle.compare(x, y)
                }
                "duration" -> Comparator { x, y ->
                    val c = x.track.durationMs.compareTo(y.track.durationMs)
                    if (c != 0) c else byTitle.compare(x, y)
                }
                "fileName" -> Comparator { x, y ->
                    val c = SortTracks.naturalCompare(x.fileNameKey, y.fileNameKey)
                    if (c != 0) c else byTitle.compare(x, y)
                }
                else -> byTitle
            }
            // Mirror SortTracks exactly: path/id tie-breakers, desc
            // reverses the comparator instead of the finished list.
            val total = Comparator<Entry> { x, y ->
                val c = primary.compare(x, y)
                if (c != 0) c else {
                    val p = SortTracks.naturalCompare(x.track.path, y.track.path)
                    if (p != 0) p else x.track.id.compareTo(y.track.id)
                }
            }
            entries.sortedWith(if (sortDir == "desc") total.reversed() else total)
        }

    private companion object {
        fun baseName(track: Track): String =
            track.fileName.ifBlank { track.path.substringAfterLast('/').substringAfterLast('\\') }
    }
}
