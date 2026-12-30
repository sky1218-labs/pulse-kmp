package dev.pulse.kmp.data

/** Strict search: EVERY keyword must be a literal case-insensitive substring of title/artist/album/file name. Blank matches all. */
object TrackSearch {

    private val WHITESPACE = Regex("\\s+")

    fun matches(track: Track, query: String): Boolean = matches(track, keywords(query))

    private fun matches(track: Track, keywords: List<String>): Boolean {
        if (keywords.isEmpty()) return true
        val fields = listOf(
            track.title,
            track.displayTitle,
            track.artist,
            track.album,
            track.fileName,
            track.path.substringAfterLast('/'),
        ).map { ChineseFold.fold(it.lowercase()) }
        return keywords.all { keyword -> fields.any { it.contains(keyword) } }
    }

    fun filter(tracks: List<Track>, query: String): List<Track> {
        if (query.isBlank()) return tracks
        val keywords = keywords(query)
        return tracks.filter { matches(it, keywords) }
    }

    fun matchesName(name: String, query: String): Boolean {
        val keywords = keywords(query)
        if (keywords.isEmpty()) return true
        val foldedName = ChineseFold.fold(name.lowercase())
        return keywords.all { foldedName.contains(it) }
    }

    /** Shared with [TrackIndex] so both paths split/fold identically. */
    internal fun keywords(query: String): List<String> =
        ChineseFold.fold(query.trim().lowercase()).split(WHITESPACE).filter { it.isNotEmpty() }
}
