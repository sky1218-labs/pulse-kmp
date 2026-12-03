package dev.pulse.kmp.data

/** Strict search: EVERY keyword must be a literal case-insensitive substring of title/artist/album/file name. Blank matches all. */
object TrackSearch {

    fun matches(track: Track, query: String): Boolean {
        val keywords = keywords(query)
        if (keywords.isEmpty()) return true
        val fields = listOf(
            track.title,
            track.displayTitle,
            track.artist,
            track.album,
            track.path.substringAfterLast('/'),
        ).map { it.lowercase() }
        return keywords.all { kw -> fields.any { it.contains(kw) } }
    }

    fun filter(tracks: List<Track>, query: String): List<Track> =
        if (query.isBlank()) tracks else tracks.filter { matches(it, query) }

    fun matchesName(name: String, query: String): Boolean {
        val keywords = keywords(query)
        if (keywords.isEmpty()) return true
        val n = name.lowercase()
        return keywords.all { n.contains(it) }
    }

    private fun keywords(query: String): List<String> =
        query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
}
