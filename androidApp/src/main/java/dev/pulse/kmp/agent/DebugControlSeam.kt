package dev.pulse.kmp.agent

import dev.pulse.kmp.ui.AppViewModel

/**
 * Bridge for the debug-only agent control receiver (src/debug). Release
 * registers the same callbacks but has no receiver to call them, so
 * behavior is unchanged. Callbacks must run on the main thread.
 */
object DebugControlSeam {
    @Volatile
    var viewModel: AppViewModel? = null

    /** Screen names: home/player/playlists/favorites/scanner/settings. */
    @Volatile
    var onNavigateToScreen: ((String) -> Boolean)? = null

    @Volatile
    var onNavigateBack: (() -> Boolean)? = null

    /** Stable key of the visible screen, e.g. "home" or "playlist:<id>". */
    @Volatile
    var currentScreenName: String = "unknown"
}
