package dev.pulse.kmp.data

/**
 * Precomputed search/sort index over one track list: one pass builds
 * pre-folded haystacks and cached sort orders, instead of re-folding
 * fields per keystroke on the main thread. Semantics mirror
 * [TrackSearch.filter] + [SortTracks.sort] exactly — whitespace-split
 * keywords cannot contain the '\n' field separator, so "haystack
 * contains keyword" equals "any field contains keyword", and sorting
 * before filtering matches filtering then stable-sorting.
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
            fileNameKey = SortTracks.fileNameOf(track).lowercase(),
        )
    }

    private val sortedCache = mutableMapOf<Pair<String, String>, List<Entry>>()

    fun visible(
        query: String,
        favoritesOnly: Boolean,
        sortKey: String,
        sortDirection: String,
    ): List<Track> {
        val keywords = TrackSearch.keywords(query)
        return sorted(sortKey, sortDirection)
            .filter { entry ->
                (!favoritesOnly || entry.track.favorite) &&
                    keywords.all { it in entry.haystack }
            }
            .map { it.track }
    }

    private fun sorted(sortKey: String, sortDirection: String): List<Entry> =
        sortedCache.getOrPut(sortKey to sortDirection) {
            val byTitle = Comparator<Entry> { left, right ->
                val byDisplayTitle = SortTracks.naturalCompare(left.titleKey, right.titleKey)
                if (byDisplayTitle != 0) byDisplayTitle
                else SortTracks.naturalCompare(left.artistKey, right.artistKey)
            }
            val primary: Comparator<Entry> = when (sortKey) {
                "artist" -> Comparator { left, right ->
                    val byArtist = SortTracks.naturalCompare(left.artistKey, right.artistKey)
                    if (byArtist != 0) byArtist else {
                        val byAlbum = SortTracks.naturalCompare(left.albumKey, right.albumKey)
                        if (byAlbum != 0) byAlbum else byTitle.compare(left, right)
                    }
                }
                "album" -> Comparator { left, right ->
                    val byAlbum = SortTracks.naturalCompare(left.albumKey, right.albumKey)
                    if (byAlbum != 0) byAlbum else byTitle.compare(left, right)
                }
                "dateAdded" -> Comparator { left, right ->
                    val byAddedAt = left.track.addedAt.compareTo(right.track.addedAt)
                    if (byAddedAt != 0) byAddedAt else byTitle.compare(left, right)
                }
                "duration" -> Comparator { left, right ->
                    val byDuration = left.track.durationMs.compareTo(right.track.durationMs)
                    if (byDuration != 0) byDuration else byTitle.compare(left, right)
                }
                "fileName" -> Comparator { left, right ->
                    val byFileName = SortTracks.naturalCompare(left.fileNameKey, right.fileNameKey)
                    if (byFileName != 0) byFileName else byTitle.compare(left, right)
                }
                else -> byTitle
            }
            // Mirror SortTracks: path/id tie-breakers, desc reverses
            // the comparator instead of the finished list.
            val total = Comparator<Entry> { left, right ->
                val byPrimary = primary.compare(left, right)
                if (byPrimary != 0) byPrimary else {
                    val byPath = SortTracks.naturalCompare(left.track.path, right.track.path)
                    if (byPath != 0) byPath else left.track.id.compareTo(right.track.id)
                }
            }
            entries.sortedWith(if (sortDirection == "desc") total.reversed() else total)
        }

}
