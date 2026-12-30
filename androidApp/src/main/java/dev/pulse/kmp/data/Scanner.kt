package dev.pulse.kmp.data

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/** MediaStore scanning. Track ids are a stable hash of the canonical path, so rescans keep playlists/favourites/positions. */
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

    /**
     * Outcome of one MediaStore pass. A rescan is an authoritative
     * reconciliation (docs/DECISIONS.md (bb)): on [Success] the caller
     * deletes library rows the scan did not find, but only under
     * [Success.authoritativeRoots] (mounted volumes). [Failure] and a
     * degraded success (some rows could not be verified either way)
     * must never delete anything.
     */
    sealed interface ScanResult {
        data class Success(
            val tracks: List<Track>,
            val authoritativeRoots: List<String>,
            val degraded: Boolean = false,
        ) : ScanResult

        data class Failure(val message: String) : ScanResult
    }

    /** Whether a library row's file is actually still there. */
    enum class Reachability { REACHABLE, GONE, UNKNOWN }

    /**
     * A MediaStore row existing proves nothing: after an external delete
     * the stale row often survives, which is how dead tracks stayed in
     * the UI. Reachable means the file itself can be opened — by path,
     * or by content URI when scoped storage denies the raw path.
     * FileNotFound is definitive; anything else is [Reachability.UNKNOWN]
     * and must not be treated as gone.
     */
    /**
     * Pure file-state decision, split out for tests. Returns null when
     * the content URI still has to be tried. A zero-byte file is
     * UNKNOWN, never GONE: it exists (a download still writing, a
     * placeholder), so deleting its library row would lose the
     * favourite/position for a file that may become playable.
     */
    fun reachabilityForFile(
        isFile: Boolean,
        length: Long,
        exists: Boolean,
        hasContentUri: Boolean,
    ): Reachability? = when {
        isFile && length > 0L -> Reachability.REACHABLE
        isFile -> Reachability.UNKNOWN
        !exists && !hasContentUri -> Reachability.GONE
        exists && !hasContentUri -> Reachability.UNKNOWN
        else -> null
    }

    /** Pure URI-state decision: a zero-size descriptor is UNKNOWN, as above. */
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
        } catch (t: SecurityException) {
            // Fall through to the content URI.
        }
        if (track.contentUri.isBlank()) return Reachability.UNKNOWN
        return uriState(context, track.contentUri)
    }

    /** Open the content URI itself: stale rows fail with FileNotFound. */
    fun uriState(context: Context, contentUri: String): Reachability {
        if (contentUri.isBlank()) return Reachability.GONE
        return try {
            val descriptor = context.contentResolver
                .openFileDescriptor(Uri.parse(contentUri), "r")
            val state = reachabilityForUriSize(descriptor?.statSize)
            descriptor?.close()
            state
        } catch (t: FileNotFoundException) {
            Reachability.GONE
        } catch (t: Throwable) {
            Reachability.UNKNOWN
        }
    }

    /**
     * Roots of currently mounted storage volumes. Only rows under a
     * mounted root may be deleted by a rescan; an unmounted SD card's
     * tracks survive until the card returns.
     */
    fun mountedRoots(context: Context): List<String> {
        val roots = LinkedHashSet<String>()
        try {
            val primary = Environment.getExternalStorageDirectory()
            if (isMounted(primary)) roots += MediaPaths.canonicalize(primary.absolutePath)
        } catch (t: Throwable) {
            // Primary state unknown: leave it out, deleting nothing there.
        }
        try {
            // App-specific dirs exist per volume: <root>/Android/data/<pkg>/files
            for (dir in context.getExternalFilesDirs(null)) {
                if (dir == null) continue
                val root = volumeRootOf(dir.absolutePath) ?: continue
                if (isMounted(File(root))) roots += MediaPaths.canonicalize(root)
            }
        } catch (t: Throwable) {
            // Secondary volumes unknown: keep their tracks.
        }
        return roots.toList()
    }

    private fun isMounted(dir: File): Boolean = try {
        val state = Environment.getExternalStorageState(dir)
        state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
    } catch (t: Throwable) {
        false
    }

    /** "/storage/1234-ABCD/Android/data/pkg/files" -> "/storage/1234-ABCD". */
    fun volumeRootOf(path: String): String? {
        val marker = "/Android/data/"
        val idx = path.indexOf(marker)
        if (idx <= 0) return null
        return path.substring(0, idx)
    }

    /**
     * Every music file MediaStore knows, verified to still exist.
     * Stale rows (file deleted externally, index not yet updated) are
     * dropped here so they can neither re-enter nor keep a dead library
     * row alive. Query errors are [ScanResult.Failure], never an empty
     * success — empty success means the library really is empty.
     */
    fun queryAllMediaStore(context: Context, now: Long): ScanResult {
        val out = ArrayList<Track>()
        var degraded = false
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
                    val raw = it.getString(pathCol) ?: continue
                    val path = MediaPaths.canonicalize(raw)
                    if (!isAudioExtension(path)) continue
                    val title = if (titleCol >= 0) it.getString(titleCol)?.trim().orEmpty() else ""
                    // DISPLAY_NAME follows an external rename immediately;
                    // TITLE (tag / stale scan value) does not (DECISIONS (ap)).
                    val displayName = if (displayNameCol >= 0) {
                        it.getString(displayNameCol)?.trim().orEmpty()
                    } else {
                        ""
                    }
                    val track = Track(
                        id = trackIdForPath(path),
                        path = path,
                        title = title.ifBlank { File(path).nameWithoutExtension },
                        artist = LibraryNormalize.normalizeMetadata(
                            if (artistCol >= 0) it.getString(artistCol)?.trim().orEmpty() else "",
                        ),
                        album = LibraryNormalize.normalizeMetadata(
                            if (albumCol >= 0) it.getString(albumCol)?.trim().orEmpty() else "",
                        ),
                        durationMs = if (durationCol >= 0) it.getLong(durationCol) else 0L,
                        fileSizeBytes = if (sizeCol >= 0) it.getLong(sizeCol) else 0L,
                        // DATE_ADDED (seconds) is when the file joined
                        // the device library; stamping scan time made
                        // every rescan look like a fresh import and
                        // "recently added" meaningless. No value: now.
                        addedAt = if (dateAddedCol >= 0 && it.getLong(dateAddedCol) > 0L) {
                            it.getLong(dateAddedCol) * 1000L
                        } else {
                            now
                        },
                        fileName = displayName.ifBlank { File(path).name },
                        contentUri = if (idCol >= 0) {
                            android.content.ContentUris.withAppendedId(collection, it.getLong(idCol)).toString()
                        } else {
                            ""
                        },
                    )
                    when (reachability(context, track)) {
                        Reachability.REACHABLE -> out += track
                        Reachability.GONE -> Unit // stale row: file is gone
                        Reachability.UNKNOWN -> {
                            // Cannot prove it either way: keep the row in
                            // the result but forbid deletions this pass.
                            degraded = true
                            out += track
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            return ScanResult.Failure(t.message ?: "MediaStore query failed")
        }
        return ScanResult.Success(out, mountedRoots(context), degraded)
    }
}
