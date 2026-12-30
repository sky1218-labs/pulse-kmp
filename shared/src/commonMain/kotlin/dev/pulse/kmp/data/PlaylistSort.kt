package dev.pulse.kmp.data

/** Sort orders for the playlist LIST (tracks inside a playlist use [SortTracks]). */
object PlaylistSort {

    val KEYS = listOf("recent", "name", "created", "count")

    fun defaultDirection(key: String): String = if (key == "name") "asc" else "desc"

    fun sort(playlists: List<Playlist>, key: String, dir: String): List<Playlist> {
        val primary: Comparator<Playlist> = when (key) {
            "name" -> Comparator { left, right -> SortTracks.naturalCompare(left.name, right.name) }
            "created" -> Comparator { left, right ->
                val byCreatedAt = left.createdAt.compareTo(right.createdAt)
                if (byCreatedAt != 0) byCreatedAt
                else SortTracks.naturalCompare(left.name, right.name)
            }
            "count" -> Comparator { left, right ->
                val byTrackCount = left.trackIds.size.compareTo(right.trackIds.size)
                if (byTrackCount != 0) byTrackCount
                else SortTracks.naturalCompare(left.name, right.name)
            }
            else -> Comparator { left, right ->
                val byUpdatedAt = left.updatedAt.compareTo(right.updatedAt)
                if (byUpdatedAt != 0) byUpdatedAt
                else SortTracks.naturalCompare(left.name, right.name)
            }
        }
        // Total order (id tie-breaker); desc reverses the comparator,
        // same rule as SortTracks.
        val total = Comparator<Playlist> { left, right ->
            val byPrimary = primary.compare(left, right)
            if (byPrimary != 0) byPrimary else left.id.compareTo(right.id)
        }
        return playlists.sortedWith(if (dir == "desc") total.reversed() else total)
    }
}
