package dev.pulse.kmp.data

/**
 * iOS placeholder actual: percent-encodes the characters that would
 * break a file URI (space, `#`, `%`, `?`). The iOS app itself is not
 * built yet — this exists so the shared module compiles for iOS
 * targets when they are enabled on a Mac.
 */
actual fun platformMediaUri(path: String): String {
    if ("://" in path) return path
    val normalized = MediaPaths.canonicalize(path)
    val absolute = if (normalized.startsWith("/")) normalized else "/$normalized"
    val sb = StringBuilder("file://")
    for (c in absolute) {
        when (c) {
            ' ' -> sb.append("%20")
            '#' -> sb.append("%23")
            '%' -> sb.append("%25")
            '?' -> sb.append("%3F")
            else -> sb.append(c)
        }
    }
    return sb.toString()
}
