package dev.pulse.kmp.data

import java.net.URI

actual fun platformMediaUri(path: String): String {
    if ("://" in path) return path
    val normalized = MediaPaths.canonicalize(path)
    val absolutePath = if (normalized.startsWith("/")) normalized else "/$normalized"
    return URI("file", "", absolutePath, null).toASCIIString()
}
