package dev.pulse.kmp.data

/** Library sort orders with natural comparison ("Track 2" before "Track 10") and tie-breakers. */
object SortTracks {

    val KEYS = listOf("title", "artist", "album", "dateAdded", "duration", "fileName")

    fun defaultDirection(key: String): String = if (key == "dateAdded") "desc" else "asc"

    /** Natural string comparison: digit runs compare numerically. */
    fun naturalCompare(left: String, right: String): Int {
        var leftIndex = 0
        var rightIndex = 0
        while (leftIndex < left.length && rightIndex < right.length) {
            val leftChar = left[leftIndex]
            val rightChar = right[rightIndex]
            if (leftChar.isDigit() && rightChar.isDigit()) {
                var leftRunEnd = leftIndex
                while (leftRunEnd < left.length && left[leftRunEnd].isDigit()) leftRunEnd++
                var rightRunEnd = rightIndex
                while (rightRunEnd < right.length && right[rightRunEnd].isDigit()) rightRunEnd++
                val leftDigits = left.substring(leftIndex, leftRunEnd).trimStart('0')
                val rightDigits = right.substring(rightIndex, rightRunEnd).trimStart('0')
                if (leftDigits.length != rightDigits.length) {
                    return leftDigits.length - rightDigits.length
                }
                val byDigits = leftDigits.compareTo(rightDigits)
                if (byDigits != 0) return byDigits
                leftIndex = leftRunEnd
                rightIndex = rightRunEnd
            } else {
                val byChar = leftChar.lowercaseChar().compareTo(rightChar.lowercaseChar())
                if (byChar != 0) return byChar
                leftIndex++
                rightIndex++
            }
        }
        return (left.length - leftIndex) - (right.length - rightIndex)
    }

    /** Display file name, falling back to the path's last segment. Shared with [TrackIndex]. */
    internal fun fileNameOf(track: Track): String =
        track.fileName.ifBlank { track.path.substringAfterLast('/').substringAfterLast('\\') }

    fun sort(tracks: List<Track>, key: String, dir: String): List<Track> {
        val byTitle = Comparator<Track> { left, right ->
            val byDisplayTitle = naturalCompare(left.displayTitle, right.displayTitle)
            if (byDisplayTitle != 0) byDisplayTitle else naturalCompare(left.artist, right.artist)
        }
        val primary: Comparator<Track> = when (key) {
            "artist" -> Comparator { left, right ->
                val byArtist = naturalCompare(left.artist, right.artist)
                if (byArtist != 0) byArtist else {
                    val byAlbum = naturalCompare(left.album, right.album)
                    if (byAlbum != 0) byAlbum else byTitle.compare(left, right)
                }
            }
            "album" -> Comparator { left, right ->
                val byAlbum = naturalCompare(left.album, right.album)
                if (byAlbum != 0) byAlbum else byTitle.compare(left, right)
            }
            "dateAdded" -> Comparator { left, right ->
                val byAddedAt = left.addedAt.compareTo(right.addedAt)
                if (byAddedAt != 0) byAddedAt else byTitle.compare(left, right)
            }
            "duration" -> Comparator { left, right ->
                val byDuration = left.durationMs.compareTo(right.durationMs)
                if (byDuration != 0) byDuration else byTitle.compare(left, right)
            }
            "fileName" -> Comparator { left, right ->
                val byFileName = naturalCompare(fileNameOf(left), fileNameOf(right))
                if (byFileName != 0) byFileName else byTitle.compare(left, right)
            }
            else -> byTitle
        }
        // Total order (path/id tie-breakers); desc reverses the
        // comparator, not the finished list, so ties flip too.
        val total = Comparator<Track> { left, right ->
            val byPrimary = primary.compare(left, right)
            if (byPrimary != 0) byPrimary else {
                val byPath = naturalCompare(left.path, right.path)
                if (byPath != 0) byPath else left.id.compareTo(right.id)
            }
        }
        return tracks.sortedWith(if (dir == "desc") total.reversed() else total)
    }
}
