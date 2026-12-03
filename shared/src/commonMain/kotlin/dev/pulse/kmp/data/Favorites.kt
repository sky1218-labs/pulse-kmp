package dev.pulse.kmp.data

/**
 * Favourites ("最愛") as a virtual collection over the library:
 * the heart flag lives on [Track.favorite]; the Playlists tab shows
 * a pinned Favorites entry listing every flagged track. Pure
 * functions so the toggle/filter rules are unit-tested in commonTest.
 */
object Favorites {

    /** All favourite tracks, in library order (stable for the UI). */
    fun favoriteTracks(tracks: List<Track>): List<Track> =
        tracks.filter { it.favorite }

    /** Flip one track's heart flag; unknown ids leave the list untouched. */
    fun toggle(tracks: List<Track>, trackId: String): List<Track> =
        tracks.map { if (it.id == trackId) it.copy(favorite = !it.favorite) else it }
}
