package dev.pulse.kmp.data

/**
 * Path and file-URI helpers shared by the scanner and the player.
 * Track identity is the canonical path, so a rescan of the same file
 * must produce the same string the library already stored.
 *
 * KMP note: [canonicalize] and [isUnder] are pure and live in
 * commonMain. [mediaUri] needs platform URI encoding, so it is an
 * expect/actual pair (java.net.URI on Android/JVM, percent-encoding
 * on iOS).
 */
object MediaPaths {

    fun canonicalize(path: String): String {
        val normalized = path.replace('\\', '/').trim()
        val absolute = normalized.startsWith("/")
        val parts = ArrayDeque<String>()
        for (segment in normalized.split('/')) {
            when (segment) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(segment)
            }
        }
        val joined = parts.joinToString("/")
        return if (absolute) "/$joined" else joined
    }

    /** True when [path] is [folder] itself or a file/dir inside it. */
    fun isUnder(path: String, folder: String): Boolean {
        val p = canonicalize(path)
        val f = canonicalize(folder).trimEnd('/')
        // The filesystem root contains every absolute path (full-device
        // auto-scan merges with successfulFolders = ["/"]).
        if (f.isEmpty()) return p.startsWith("/")
        return p == f || p.startsWith("$f/")
    }

    /**
     * A file URI ExoPlayer can open. Raw `file://` plus an unescaped
     * path drops everything after `#` and rejects spaces, so a tap on
     * the next song never starts.
     */
    fun mediaUri(path: String): String = platformMediaUri(path)
}

/** Platform file-URI encoding for [MediaPaths.mediaUri]. */
expect fun platformMediaUri(path: String): String
