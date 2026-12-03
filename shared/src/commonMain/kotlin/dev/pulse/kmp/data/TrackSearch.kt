package dev.pulse.kmp.data

/**
 * Strict library search (v1.0.5): a track appears only when the
 * query really occurs in it. The query is split on whitespace into
 * keywords; EVERY keyword must be a case-insensitive substring of
 * at least one searchable field (title, artist, album, file name).
 * No fuzzy/partial-token matching — a keyword that is not literally
 * contained in the track filters it out, so results never include
 * unrelated songs. Blank query matches everything (no filtering).
 */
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

    /** Same strict rule for playlist names (every keyword contained). */
    fun matchesName(name: String, query: String): Boolean {
        val keywords = keywords(query)
        if (keywords.isEmpty()) return true
        val n = name.lowercase()
        return keywords.all { n.contains(it) }
    }

    private fun keywords(query: String): List<String> =
        query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
}
