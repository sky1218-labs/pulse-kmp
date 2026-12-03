package dev.pulse.kmp.data

/** Favourites ("最愛") as a virtual collection over [Track.favorite]. */
object Favorites {

    fun favoriteTracks(tracks: List<Track>): List<Track> =
        tracks.filter { it.favorite }

    /** Flip one track's heart flag; unknown ids leave the list untouched. */
    fun toggle(tracks: List<Track>, trackId: String): List<Track> =
        tracks.map { if (it.id == trackId) it.copy(favorite = !it.favorite) else it }
}
