package dev.pulse.kmp.data

/** Path helpers. Track identity is the canonical path — rescans must reproduce the stored string. */
object MediaPaths {

    fun canonicalize(path: String): String {
        val normalized = path.replace('\\', '/').trim()
        val isAbsolute = normalized.startsWith("/")
        val parts = ArrayDeque<String>()
        for (segment in normalized.split('/')) {
            when (segment) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(segment)
            }
        }
        val joined = parts.joinToString("/")
        return if (isAbsolute) "/$joined" else joined
    }

    fun isUnder(path: String, folder: String): Boolean {
        val canonicalPath = canonicalize(path)
        val canonicalFolder = canonicalize(folder).trimEnd('/')
        // Only "/" is root; a blank folder matches nothing, else a blank
        // successfulFolders entry would prune the whole library.
        if (canonicalFolder.isEmpty()) {
            return folder.trim() == "/" && canonicalPath.startsWith("/")
        }
        return canonicalPath == canonicalFolder ||
            canonicalPath.startsWith("$canonicalFolder/")
    }

    /** File URI ExoPlayer can open. Raw unescaped paths break on `#`/spaces. */
    fun mediaUri(path: String): String = platformMediaUri(path)
}
expect fun platformMediaUri(path: String): String
