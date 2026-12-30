package dev.pulse.kmp.data

/** iOS placeholder actual (app not built yet); percent-encodes space/`#`/`%`/`?`. */
actual fun platformMediaUri(path: String): String {
    if ("://" in path) return path
    val normalized = MediaPaths.canonicalize(path)
    val absolutePath = if (normalized.startsWith("/")) normalized else "/$normalized"
    val uri = StringBuilder("file://")
    for (character in absolutePath) {
        when (character) {
            ' ' -> uri.append("%20")
            '#' -> uri.append("%23")
            '%' -> uri.append("%25")
            '?' -> uri.append("%3F")
            else -> uri.append(character)
        }
    }
    return uri.toString()
}
