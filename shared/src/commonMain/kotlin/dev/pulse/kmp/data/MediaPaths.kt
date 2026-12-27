package dev.pulse.kmp.data

/** Path helpers. Track identity is the canonical path — rescans must reproduce the stored string. */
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

    fun isUnder(path: String, folder: String): Boolean {
        val p = canonicalize(path)
        val f = canonicalize(folder).trimEnd('/')
        // Only "/" is root; an empty folder matches nothing (else a blank
        // successfulFolders entry would prune the whole library).
        if (f.isEmpty()) return folder.trim() == "/" && p.startsWith("/")
        return p == f || p.startsWith("$f/")
    }

    /** File URI ExoPlayer can open. Raw unescaped paths break on `#`/spaces. */
    fun mediaUri(path: String): String = platformMediaUri(path)
}
expect fun platformMediaUri(path: String): String
