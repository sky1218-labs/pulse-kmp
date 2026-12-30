package dev.pulse.kmp.data

/** Sort orders for the playlist LIST (tracks inside a playlist use [SortTracks]). */
object PlaylistSort {

    val KEYS = listOf("recent", "name", "created", "count")

    fun defaultDir(key: String): String = if (key == "name") "asc" else "desc"

    fun sort(playlists: List<Playlist>, key: String, dir: String): List<Playlist> {
        val primary: Comparator<Playlist> = when (key) {
            "name" -> Comparator { x, y -> SortTracks.naturalCompare(x.name, y.name) }
            "created" -> Comparator { x, y ->
                val c = x.createdAt.compareTo(y.createdAt)
                if (c != 0) c else SortTracks.naturalCompare(x.name, y.name)
            }
            "count" -> Comparator { x, y ->
                val c = x.trackIds.size.compareTo(y.trackIds.size)
                if (c != 0) c else SortTracks.naturalCompare(x.name, y.name)
            }
            else -> Comparator { x, y ->
                val c = x.updatedAt.compareTo(y.updatedAt)
                if (c != 0) c else SortTracks.naturalCompare(x.name, y.name)
            }
        }
        // Total order (id tie-breaker) + comparator reversal for desc,
        // same rule as SortTracks: equal-key rows are deterministic.
        val total = Comparator<Playlist> { x, y ->
            val c = primary.compare(x, y)
            if (c != 0) c else x.id.compareTo(y.id)
        }
        return playlists.sortedWith(if (dir == "desc") total.reversed() else total)
    }
}
