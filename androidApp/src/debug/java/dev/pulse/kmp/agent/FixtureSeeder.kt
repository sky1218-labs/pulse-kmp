package dev.pulse.kmp.agent

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Seeds deterministic fixture tracks into MediaStore so agent tests run
 * the real scan/merge/playback pipeline instead of a fake player.
 * Debug source set only: this class must never reach a release build.
 * Call [seed] and [clear] off the main thread; WAV generation and
 * MediaStore writes are blocking I/O.
 */
object FixtureSeeder {

    const val SAMPLE_RATE_HZ = 22050
    const val ARTIST = "PulseAgent"
    const val ALBUM = "PulseAgent Fixtures"
    const val RELATIVE_PATH = "Music/PulseAgentFixtures"

    private const val BITS_PER_SAMPLE = 16
    private const val CHANNEL_COUNT = 1
    private const val BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8
    private const val WAV_HEADER_BYTES = 44
    private const val AMPLITUDE = 0.3
    private const val FADE_MILLISECONDS = 10
    private const val BROKEN_SIZE_BYTES = 64 * 1024

    // Column names as literals: RELATIVE_PATH/IS_PENDING/DURATION
    // constants only exist on API 29+, minSdk is 24.
    private const val COLUMN_RELATIVE_PATH = "relative_path"
    private const val COLUMN_IS_PENDING = "is_pending"
    private const val COLUMN_DURATION = "duration"

    data class FixtureSpec(
        val fileName: String,
        val title: String,
        val durationSeconds: Int,
        val frequencyHz: Int,
        val mimeType: String,
        val isBroken: Boolean = false,
    )

    val fixtures: List<FixtureSpec> = listOf(
        FixtureSpec("pulse-agent-01.wav", "pulse-agent-01", 5, 440, "audio/x-wav"),
        FixtureSpec("pulse-agent-02.wav", "pulse-agent-02", 12, 554, "audio/x-wav"),
        FixtureSpec("pulse-agent-03.wav", "pulse-agent-03", 25, 659, "audio/x-wav"),
        FixtureSpec("pulse-agent-04.wav", "pulse-agent-04", 40, 784, "audio/x-wav"),
        FixtureSpec("pulse-agent-05.wav", "pulse-agent-05", 65, 880, "audio/x-wav"),
        FixtureSpec("pulse-agent-short.wav", "pulse-agent-short", 2, 330, "audio/x-wav"),
        FixtureSpec("pulse-agent-中文.wav", "pulse-agent-中文", 8, 523, "audio/x-wav"),
        FixtureSpec("pulse-agent-broken.mp3", "pulse-agent-broken", 0, 0, "audio/mpeg", isBroken = true),
    )

    /** Replaces any previous fixture set; returns files seeded. */
    fun seed(context: Context): Int {
        clear(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            seedViaMediaStore(context)
        } else {
            seedViaLegacyFiles(context)
        }
    }

    /**
     * Deletes only fixture entries under [RELATIVE_PATH]; user music is
     * never matched. Returns entries deleted.
     */
    fun clear(context: Context): Int {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val (selection, arguments) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Provider stores a trailing slash; match both spellings of
            // exactly this directory, never a bare LIKE over all music.
            ("($COLUMN_RELATIVE_PATH = ? OR $COLUMN_RELATIVE_PATH = ?" +
                " OR $COLUMN_RELATIVE_PATH LIKE ?)") to
                arrayOf(RELATIVE_PATH, "$RELATIVE_PATH/", "$RELATIVE_PATH/%")
        } else {
            @Suppress("DEPRECATION")
            val directory = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "PulseAgentFixtures",
            )
            "${MediaStore.Audio.Media.DATA} LIKE ?" to arrayOf("${directory.absolutePath}/%")
        }
        val uris = mutableListOf<Uri>()
        resolver.query(
            collection,
            arrayOf(MediaStore.Audio.Media._ID),
            selection,
            arguments,
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            while (cursor.moveToNext()) {
                uris += ContentUris.withAppendedId(collection, cursor.getLong(idColumn))
            }
        }
        var deletedCount = 0
        for (uri in uris) {
            // A row owned by a previous install may need user consent on
            // API 30+; count only deletions that actually happened.
            val deleted = runCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
            if (deleted > 0) deletedCount++
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "PulseAgentFixtures",
            ).listFiles()?.forEach { file -> file.delete() }
        }
        return deletedCount
    }

    private fun seedViaMediaStore(context: Context): Int {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        var seededCount = 0
        for (fixture in fixtures) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fixture.fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, fixture.mimeType)
                put(COLUMN_RELATIVE_PATH, RELATIVE_PATH)
                put(MediaStore.Audio.Media.TITLE, fixture.title)
                put(MediaStore.Audio.Media.ARTIST, ARTIST)
                put(MediaStore.Audio.Media.ALBUM, ALBUM)
                // Scanner only admits IS_MUSIC/IS_PODCAST rows.
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(COLUMN_DURATION, fixture.durationSeconds * 1000L)
                put(COLUMN_IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: continue
            val written = runCatching {
                resolver.openOutputStream(uri)?.use { output ->
                    output.write(bytesFor(fixture))
                } ?: error("no output stream for $uri")
            }.isSuccess
            if (!written) {
                runCatching { resolver.delete(uri, null, null) }
                continue
            }
            // Clearing IS_PENDING publishes the row and triggers the
            // provider metadata scan that fills duration/size.
            val published = runCatching {
                resolver.update(
                    uri,
                    ContentValues().apply { put(COLUMN_IS_PENDING, 0) },
                    null,
                    null,
                )
            }.getOrDefault(0)
            if (published > 0) seededCount++
        }
        return seededCount
    }

    private fun seedViaLegacyFiles(context: Context): Int {
        @Suppress("DEPRECATION")
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "PulseAgentFixtures",
        )
        if (!directory.exists() && !directory.mkdirs()) return 0
        val paths = mutableListOf<String>()
        for (fixture in fixtures) {
            val file = File(directory, fixture.fileName)
            val written = runCatching { file.writeBytes(bytesFor(fixture)) }.isSuccess
            if (written) paths += file.absolutePath
        }
        if (paths.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        }
        return paths.size
    }

    fun bytesFor(fixture: FixtureSpec): ByteArray =
        if (fixture.isBroken) {
            brokenBytes()
        } else {
            wavBytes(durationSeconds = fixture.durationSeconds, frequencyHz = fixture.frequencyHz)
        }

    /** Deterministic garbage: no ID3 header, no MP3 frame sync. */
    fun brokenBytes(): ByteArray {
        val pattern = "PULSE-AGENT-BROKEN-FIXTURE!".toByteArray(Charsets.US_ASCII)
        return ByteArray(BROKEN_SIZE_BYTES) { index -> pattern[index % pattern.size] }
    }

    /** 16-bit PCM mono sine WAV with short fades against clicks. */
    fun wavBytes(durationSeconds: Int, frequencyHz: Int): ByteArray {
        require(durationSeconds > 0) { "durationSeconds must be positive" }
        require(frequencyHz > 0) { "frequencyHz must be positive" }
        val sampleCount = SAMPLE_RATE_HZ * durationSeconds
        val dataBytes = sampleCount * BYTES_PER_SAMPLE * CHANNEL_COUNT
        val bytes = ByteArray(WAV_HEADER_BYTES + dataBytes)
        writeAscii(bytes, 0, "RIFF")
        writeLittleEndianInt(bytes, 4, WAV_HEADER_BYTES - 8 + dataBytes)
        writeAscii(bytes, 8, "WAVE")
        writeAscii(bytes, 12, "fmt ")
        writeLittleEndianInt(bytes, 16, 16)
        writeLittleEndianShort(bytes, 20, 1)
        writeLittleEndianShort(bytes, 22, CHANNEL_COUNT)
        writeLittleEndianInt(bytes, 24, SAMPLE_RATE_HZ)
        writeLittleEndianInt(bytes, 28, SAMPLE_RATE_HZ * CHANNEL_COUNT * BYTES_PER_SAMPLE)
        writeLittleEndianShort(bytes, 32, CHANNEL_COUNT * BYTES_PER_SAMPLE)
        writeLittleEndianShort(bytes, 34, BITS_PER_SAMPLE)
        writeAscii(bytes, 36, "data")
        writeLittleEndianInt(bytes, 40, dataBytes)
        val fadeSampleCount = SAMPLE_RATE_HZ * FADE_MILLISECONDS / 1000
        for (sampleIndex in 0 until sampleCount) {
            val fadeGain = when {
                sampleIndex < fadeSampleCount -> sampleIndex.toDouble() / fadeSampleCount
                sampleIndex >= sampleCount - fadeSampleCount ->
                    (sampleCount - 1 - sampleIndex).toDouble() / fadeSampleCount
                else -> 1.0
            }
            val phase = 2.0 * PI * frequencyHz * sampleIndex / SAMPLE_RATE_HZ
            val value = (sin(phase) * AMPLITUDE * fadeGain * Short.MAX_VALUE).toInt()
            writeLittleEndianShort(bytes, WAV_HEADER_BYTES + sampleIndex * BYTES_PER_SAMPLE, value)
        }
        return bytes
    }

    private fun writeAscii(bytes: ByteArray, offset: Int, text: String) {
        text.toByteArray(Charsets.US_ASCII).copyInto(bytes, offset)
    }

    private fun writeLittleEndianInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value shr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeLittleEndianShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }
}
