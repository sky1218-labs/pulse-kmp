package dev.pulse.kmp.data

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

// Track ids hash the canonical path, so rescans keep playlists/positions.
object Scanner {

    // m4b/mp4/amr are audiobook/voice formats Media3 plays; without them
    // long-form downloads in those containers never enter the library.
    private val AUDIO_EXTENSIONS =
        setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "m4b", "mp4", "opus", "amr")

    fun isAudioExtension(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

    /**
     * Selection for the library query. Music and podcasts are in; an m4b
     * row is in even when the indexer left IS_MUSIC unset (audiobooks).
     * Pending/trashed rows (API 30+) are not playable library tracks.
     */
    fun selectionForSdk(sdkInt: Int): String {
        val base = "(${MediaStore.Audio.Media.IS_MUSIC} != 0" +
            " OR ${MediaStore.Audio.Media.IS_PODCAST} != 0" +
            " OR ${MediaStore.Audio.Media.DATA} LIKE '%.m4b'" +
            " OR ${MediaStore.Audio.Media.DATA} LIKE '%.M4B')"
        // Column names as literals: the constants only exist on API 30+.
        return if (sdkInt >= 30) "$base AND is_pending = 0 AND is_trashed = 0" else base
    }

    fun trackIdForPath(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "t_" + hex.substring(0, TRACK_ID_HEX_LENGTH)
    }

    fun requestMediaScan(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        } catch (ignored: Throwable) {
            // Indexing is a hint; the next scan picks up whatever MediaStore knows.
        }
    }

    // Rescan is authoritative reconciliation (DECISIONS (bb)): on Success
    // the caller deletes unfound rows only under authoritativeRoots
    // (mounted volumes). Failure/degraded success must never delete.
    sealed interface ScanResult {
        data class Success(
            val tracks: List<Track>,
            val authoritativeRoots: List<String>,
            val isDegraded: Boolean = false,
        ) : ScanResult

        data class Failure(val message: String) : ScanResult
    }

    enum class Reachability { REACHABLE, GONE, UNKNOWN }

    // A surviving MediaStore row proves nothing after an external delete;
    // reachable means the file itself opens (path, else content URI).
    // Pure decision for tests; null = try the URI. Zero-byte is UNKNOWN,
    // never GONE: a still-downloading file must keep its row/position.
    fun reachabilityForFile(
        isFile: Boolean,
        lengthBytes: Long,
        fileExists: Boolean,
        hasContentUri: Boolean,
    ): Reachability? = when {
        isFile && lengthBytes > 0L -> Reachability.REACHABLE
        isFile -> Reachability.UNKNOWN
        !fileExists && !hasContentUri -> Reachability.GONE
        fileExists && !hasContentUri -> Reachability.UNKNOWN
        else -> null
    }

    // Zero-size descriptor is UNKNOWN, as above.
    fun reachabilityForUriSize(statSize: Long?): Reachability = when {
        statSize == null -> Reachability.UNKNOWN
        statSize == 0L -> Reachability.UNKNOWN
        else -> Reachability.REACHABLE
    }

    fun reachability(context: Context, track: Track): Reachability {
        val file = File(track.path)
        try {
            reachabilityForFile(
                file.isFile, file.length(), file.exists(), track.contentUri.isNotBlank(),
            )?.let { return it }
        } catch (ignored: SecurityException) {
            // Fall through to the content URI.
        }
        if (track.contentUri.isBlank()) return Reachability.UNKNOWN
        return reachabilityForUri(context, track.contentUri)
    }

    // Open the URI itself: stale rows fail with FileNotFound (definitive);
    // any other failure is UNKNOWN and must not be treated as gone.
    fun reachabilityForUri(context: Context, contentUri: String): Reachability {
        if (contentUri.isBlank()) return Reachability.GONE
        return try {
            val descriptor = context.contentResolver
                .openFileDescriptor(Uri.parse(contentUri), "r")
            val reachability = reachabilityForUriSize(descriptor?.statSize)
            descriptor?.close()
            reachability
        } catch (ignored: FileNotFoundException) {
            Reachability.GONE
        } catch (ignored: Throwable) {
            Reachability.UNKNOWN
        }
    }

    // Only rows under a mounted root may be deleted by a rescan; an
    // unmounted SD card's tracks survive until the card returns.
    fun mountedRoots(context: Context): List<String> {
        val roots = LinkedHashSet<String>()
        try {
            val primary = Environment.getExternalStorageDirectory()
            if (isMounted(primary)) roots += MediaPaths.canonicalize(primary.absolutePath)
        } catch (ignored: Throwable) {
            // Primary state unknown: leave it out, deleting nothing there.
        }
        try {
            // App-specific dirs exist per volume: <root>/Android/data/<pkg>/files
            for (dir in context.getExternalFilesDirs(null)) {
                if (dir == null) continue
                val root = volumeRootOf(dir.absolutePath) ?: continue
                if (isMounted(File(root))) roots += MediaPaths.canonicalize(root)
            }
        } catch (ignored: Throwable) {
            // Secondary volumes unknown: keep their tracks.
        }
        return roots.toList()
    }

    private fun isMounted(directory: File): Boolean = try {
        val state = Environment.getExternalStorageState(directory)
        state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
    } catch (ignored: Throwable) {
        false
    }

    /** "/storage/1234-ABCD/Android/data/pkg/files" -> "/storage/1234-ABCD". */
    fun volumeRootOf(path: String): String? {
        val marker = "/Android/data/"
        val markerIndex = path.indexOf(marker)
        if (markerIndex <= 0) return null
        return path.substring(0, markerIndex)
    }

    // Every MediaStore music file verified to still exist; stale rows are
    // dropped so they cannot re-enter or keep a dead row alive. Query
    // errors are Failure, never empty success (that means really empty).
    fun queryAllMediaStore(context: Context, nowMs: Long): ScanResult {
        val verifiedTracks = ArrayList<Track>()
        var isDegraded = false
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
            MediaStore.Audio.Media.DATE_ADDED,
        )
        try {
            val cursor = context.contentResolver.query(
                collection,
                projection,
                selectionForSdk(Build.VERSION.SDK_INT),
                null,
                null,
            ) ?: return ScanResult.Failure("MediaStore query returned no cursor")
            cursor.use {
                val idCol = it.getColumnIndex(MediaStore.Audio.Media._ID)
                val pathCol = it.getColumnIndex(MediaStore.Audio.Media.DATA)
                val titleCol = it.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val displayNameCol = it.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = it.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = it.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durationCol = it.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeCol = it.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val dateAddedCol = it.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                if (pathCol < 0) return ScanResult.Failure("MediaStore cursor has no DATA column")
                while (it.moveToNext()) {
                    val rawPath = it.getString(pathCol) ?: continue
                    val path = MediaPaths.canonicalize(rawPath)
                    if (!isAudioExtension(path)) continue
                    val title = textColumn(it, titleCol)
                    // DISPLAY_NAME follows an external rename; TITLE does not (DECISIONS (ap)).
                    val displayName = textColumn(it, displayNameCol)
                    val dateAddedSeconds = longColumn(it, dateAddedCol)
                    val track = Track(
                        id = trackIdForPath(path),
                        path = path,
                        title = title.ifBlank { File(path).nameWithoutExtension },
                        artist = LibraryNormalize.normalizeMetadata(textColumn(it, artistCol)),
                        album = LibraryNormalize.normalizeMetadata(textColumn(it, albumCol)),
                        durationMs = longColumn(it, durationCol),
                        fileSizeBytes = longColumn(it, sizeCol),
                        // DATE_ADDED is when the file joined the device library;
                        // scan time would make every rescan a fresh import.
                        addedAt = if (dateAddedSeconds > 0L) {
                            dateAddedSeconds * MILLIS_PER_SECOND
                        } else {
                            nowMs
                        },
                        fileName = displayName.ifBlank { File(path).name },
                        contentUri = if (idCol >= 0) {
                            ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
                        } else {
                            ""
                        },
                    )
                    when (reachability(context, track)) {
                        Reachability.REACHABLE -> verifiedTracks += track
                        Reachability.GONE -> Unit // stale row: file is gone
                        Reachability.UNKNOWN -> {
                            // Unprovable either way: keep it, forbid deletions.
                            isDegraded = true
                            verifiedTracks += track
                        }
                    }
                }
            }
        } catch (error: Throwable) {
            return ScanResult.Failure(error.message ?: "MediaStore query failed")
        }
        return ScanResult.Success(verifiedTracks, mountedRoots(context), isDegraded)
    }

    private fun textColumn(cursor: Cursor, columnIndex: Int): String =
        if (columnIndex >= 0) cursor.getString(columnIndex)?.trim().orEmpty() else ""

    private fun longColumn(cursor: Cursor, columnIndex: Int): Long =
        if (columnIndex >= 0) cursor.getLong(columnIndex) else 0L

    private const val TRACK_ID_HEX_LENGTH = 16
    private const val MILLIS_PER_SECOND = 1_000L
}
