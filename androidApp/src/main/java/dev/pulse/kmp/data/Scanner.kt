package dev.pulse.kmp.data

import android.content.Context
import android.media.MediaScannerConnection
import android.provider.MediaStore
import java.io.File
import java.security.MessageDigest

/** MediaStore scanning. Track ids are a stable hash of the canonical path, so rescans keep playlists/favourites/positions. */
object Scanner {

    private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "opus")

    fun trackIdForPath(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "t_" + hex.substring(0, 16)
    }

    /** Ask the system indexer to notice files copied in since the last scan. */
    fun kickMediaScan(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        } catch (t: Throwable) {
            // Indexing is a hint; the next scan picks up whatever MediaStore knows.
        }
    }

    /** Every music file MediaStore knows — the auto-scan source (docs/DECISIONS.md (g)). IS_MUSIC excludes ringtones/alarms. */
    fun queryAllMediaStore(context: Context, now: Long): List<Track> {
        val out = ArrayList<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
        )
        try {
            context.contentResolver.query(
                collection,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val pathCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val displayNameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durationCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                if (pathCol < 0) return out
                while (cursor.moveToNext()) {
                    val raw = cursor.getString(pathCol) ?: continue
                    val path = MediaPaths.canonicalize(raw)
                    val ext = path.substringAfterLast('.', "").lowercase()
                    if (ext !in AUDIO_EXTENSIONS) continue
                    val title = if (titleCol >= 0) cursor.getString(titleCol)?.trim().orEmpty() else ""
                    // DISPLAY_NAME follows an external rename immediately;
                    // TITLE (tag / stale scan value) does not (DECISIONS (ap)).
                    val displayName = if (displayNameCol >= 0) {
                        cursor.getString(displayNameCol)?.trim().orEmpty()
                    } else {
                        ""
                    }
                    out += Track(
                        id = trackIdForPath(path),
                        path = path,
                        title = title.ifBlank { File(path).nameWithoutExtension },
                        artist = if (artistCol >= 0) cursor.getString(artistCol)?.trim().orEmpty() else "",
                        album = if (albumCol >= 0) cursor.getString(albumCol)?.trim().orEmpty() else "",
                        durationMs = if (durationCol >= 0) cursor.getLong(durationCol) else 0L,
                        fileSizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                        addedAt = now,
                        fileName = displayName.ifBlank { File(path).name },
                        contentUri = if (idCol >= 0) {
                            android.content.ContentUris.withAppendedId(collection, cursor.getLong(idCol)).toString()
                        } else {
                            ""
                        },
                    )
                }
            }
        } catch (t: Throwable) {
            return emptyList()
        }
        return out
    }
}
