package dev.pulse.kmp.data

/** Favorites as a virtual collection over [Track.favorite]. */
object Favorites {

    fun favoriteTracks(tracks: List<Track>): List<Track> =
        tracks.filter { it.favorite }

    fun toggle(tracks: List<Track>, trackId: String): List<Track> =
        tracks.map { if (it.id == trackId) it.copy(favorite = !it.favorite) else it }
}
