package dev.pulse.kmp.data

actual fun platformMediaUri(path: String): String {
    if ("://" in path) return path
    val normalized = MediaPaths.canonicalize(path)
    val absolute = if (normalized.startsWith("/")) normalized else "/$normalized"
    // Percent-encode per UTF-8 byte. URI("file", "", path, null) left a
    // literal %20 in a file name unencoded, so the player decoded it and
    // opened a different file ("a b.mp3" instead of "a%20b.mp3").
    val sb = StringBuilder("file://")
    for (byte in absolute.toByteArray(Charsets.UTF_8)) {
        val c = byte.toInt() and 0xFF
        val ch = c.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
            ch in "-._~!$&'()*+,;=:@/"
        ) {
            sb.append(ch)
        } else {
            sb.append('%')
            sb.append("0123456789ABCDEF"[c shr 4])
            sb.append("0123456789ABCDEF"[c and 0xF])
        }
    }
    return sb.toString()
}
