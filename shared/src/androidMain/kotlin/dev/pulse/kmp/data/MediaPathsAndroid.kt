package dev.pulse.kmp.data

actual fun platformMediaUri(path: String): String {
    if ("://" in path) return path
    val normalized = MediaPaths.canonicalize(path)
    val absolutePath = if (normalized.startsWith("/")) normalized else "/$normalized"
    // Percent-encode per UTF-8 byte. URI("file", "", path, null) left a
    // literal %20 in a file name unencoded, so the player decoded it and
    // opened a different file ("a b.mp3" instead of "a%20b.mp3").
    val uri = StringBuilder("file://")
    for (byte in absolutePath.toByteArray(Charsets.UTF_8)) {
        val byteValue = byte.toInt() and 0xFF
        val character = byteValue.toChar()
        if (character in 'A'..'Z' || character in 'a'..'z' ||
            character in '0'..'9' || character in "-._~!$&'()*+,;=:@/"
        ) {
            uri.append(character)
        } else {
            uri.append('%')
            uri.append("0123456789ABCDEF"[byteValue shr 4])
            uri.append("0123456789ABCDEF"[byteValue and 0xF])
        }
    }
    return uri.toString()
}
