package dev.pulse.kmp.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.provider.MediaStore
import java.io.File
import java.security.MessageDigest

/**
 * Folder scanning, in Kotlin now (this used to be the Rust layer's one
 * real job): walk the folder tree for audio files and read their tags
 * with MediaMetadataRetriever. Track ids are a stable hash of the
 * canonical path, so rescans keep playlists/favourites/positions.
 */
object Scanner {

    private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "opus")

    fun trackIdForPath(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "t_" + hex.substring(0, 16)
    }

    fun isAudioFile(file: File): Boolean =
        file.isFile && file.extension.lowercase() in AUDIO_EXTENSIONS

    data class AudioListing(val ok: Boolean, val files: List<File>)

    /**
     * Audio files under [root]. [AudioListing.ok] is false when the top
     * directory itself cannot be listed — the caller must not delete
     * library rows for a folder it failed to read.
     */
    fun listAudioFiles(root: File): AudioListing {
        if (!root.exists() || !root.isDirectory) return AudioListing(false, emptyList())
        val top = try {
            root.listFiles()
        } catch (t: Throwable) {
            null
        } ?: return AudioListing(false, emptyList())
        val out = ArrayList<File>()
        fun walk(children: Array<File>) {
            for (child in children) {
                try {
                    if (child.isDirectory) {
                        val nested = child.listFiles() ?: continue
                        walk(nested)
                    } else if (isAudioFile(child)) {
                        out += child
                    }
                } catch (t: Throwable) {
                    // One unreadable entry must not abort the rest of the scan.
                }
            }
        }
        walk(top)
        return AudioListing(true, out)
    }

    /** Ask the system indexer to notice files copied in since the last scan. */
    fun kickMediaScan(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        } catch (t: Throwable) {
            // Indexing is a hint; the file walk still imports what it can see.
        }
    }

    /**
     * Audio MediaStore already knows about under [folders]. New copies
     * sometimes show up here before a raw directory walk can see them,
     * and the other way around — the caller unions both.
     */
    fun queryMediaStore(context: Context, folders: List<String>, now: Long): List<Track> {
        if (folders.isEmpty()) return emptyList()
        val roots = folders.map { MediaPaths.canonicalize(it) }
        val out = ArrayList<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
        )
        try {
            context.contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val pathCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durationCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                if (pathCol < 0) return out
                while (cursor.moveToNext()) {
                    val raw = cursor.getString(pathCol) ?: continue
                    val path = MediaPaths.canonicalize(raw)
                    if (roots.none { MediaPaths.isUnder(path, it) }) continue
                    val ext = path.substringAfterLast('.', "").lowercase()
                    if (ext !in AUDIO_EXTENSIONS) continue
                    val title = if (titleCol >= 0) cursor.getString(titleCol)?.trim().orEmpty() else ""
                    out += Track(
                        id = trackIdForPath(path),
                        path = path,
                        title = title.ifBlank { File(path).nameWithoutExtension },
                        artist = if (artistCol >= 0) cursor.getString(artistCol)?.trim().orEmpty() else "",
                        album = if (albumCol >= 0) cursor.getString(albumCol)?.trim().orEmpty() else "",
                        durationMs = if (durationCol >= 0) cursor.getLong(durationCol) else 0L,
                        fileSizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                        addedAt = now,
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

    /**
     * Every music file MediaStore knows about on the device — the
     * auto-scan source (docs/DECISIONS.md (g)). One indexed query with
     * READ_MEDIA_AUDIO: no folder walk, no per-file tag parsing, no
     * all-files access. Rows MediaStore does not classify as music
     * (ringtones / notifications / alarms) are excluded by IS_MUSIC.
     */
    fun queryAllMediaStore(context: Context, now: Long): List<Track> {
        val out = ArrayList<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TITLE,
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
                    out += Track(
                        id = trackIdForPath(path),
                        path = path,
                        title = title.ifBlank { File(path).nameWithoutExtension },
                        artist = if (artistCol >= 0) cursor.getString(artistCol)?.trim().orEmpty() else "",
                        album = if (albumCol >= 0) cursor.getString(albumCol)?.trim().orEmpty() else "",
                        durationMs = if (durationCol >= 0) cursor.getLong(durationCol) else 0L,
                        fileSizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                        addedAt = now,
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

    /** Read one file's tags; falls back to the file name as the title. */
    fun readTrack(file: File, now: Long): Track {
        val path = MediaPaths.canonicalize(
            try {
                file.canonicalPath
            } catch (t: Throwable) {
                file.absolutePath
            },
        )
        var title = ""
        var artist = ""
        var album = ""
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().orEmpty()
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim().orEmpty()
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim().orEmpty()
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (t: Throwable) {
            // Unreadable tags: the file still belongs in the library.
        } finally {
            try { retriever.release() } catch (t: Throwable) { /* ignore */ }
        }
        if (title.isBlank()) title = file.nameWithoutExtension
        return Track(
            id = trackIdForPath(path),
            path = path,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            fileSizeBytes = file.length(),
            addedAt = now,
        )
    }
}
