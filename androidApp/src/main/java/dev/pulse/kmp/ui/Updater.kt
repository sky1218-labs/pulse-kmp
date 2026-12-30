package dev.pulse.kmp.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import dev.pulse.kmp.BuildConfig
import dev.pulse.kmp.data.VersionCompare
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class ReleaseAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String? = null,
)

data class ReleaseInfo(val version: String, val asset: ReleaseAsset, val notes: String = "")

sealed interface UpdateLookup {
    data class Update(val info: ReleaseInfo) : UpdateLookup
    data object UpToDate : UpdateLookup
    data object Failed : UpdateLookup
}

/** In-app updates via GitHub releases. Android still shows its own install confirmation; nothing opens a browser. */
object Updater {

    val CURRENT_VERSION: String get() = BuildConfig.VERSION_NAME
    private const val API = "https://api.github.com/repos/sky1218-labs/pulse-kmp/releases/latest"
    private val userAgent: String get() = "Pulse/$CURRENT_VERSION (Android)"
    private val json = Json { ignoreUnknownKeys = true }

    /** Pick the install asset: release APK for preferred ABI first; debug/AAB never win. */
    fun selectAsset(
        assets: List<ReleaseAsset>,
        preferredAbis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
    ): ReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk") && !it.name.contains("debug") }
        for (abi in preferredAbis) {
            apks.firstOrNull { it.name.contains(abi) }?.let { return it }
        }
        return apks.firstOrNull { abiName ->
            !abiName.name.contains("arm64-v8a") && !abiName.name.contains("armeabi-v7a")
        } ?: apks.firstOrNull()
    }

    /** APKs are zip files. A GitHub HTML page saved as .apk must not be installed. */
    fun looksLikeApk(header: ByteArray): Boolean =
        header.size >= 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()

    fun resolveRedirect(current: String, location: String): String =
        URL(URL(current), location).toString()

    /** A redirect must never downgrade https to http. */
    fun redirectAllowed(current: String, next: String): Boolean =
        !(current.startsWith("https://", ignoreCase = true) &&
            next.startsWith("http://", ignoreCase = true))

    /** More bytes than the release metadata promised: the source is lying. */
    fun downloadExceeded(totalBytes: Long, downloadedBytes: Long): Boolean =
        totalBytes > 0L && downloadedBytes > totalBytes

    /**
     * An already-downloaded APK is only reused when it matches the
     * release metadata: exact size when known, SHA-256 when present.
     * A truncated or swapped file must re-download, not install.
     */
    fun existingTargetValid(
        fileSizeBytes: Long,
        expectedSizeBytes: Long,
        sha256Matches: Boolean?,
    ): Boolean {
        if (fileSizeBytes <= 0L) return false
        if (expectedSizeBytes > 0L && fileSizeBytes != expectedSizeBytes) return false
        if (sha256Matches == false) return false
        return true
    }

    fun parseRelease(body: String): Pair<String, List<ReleaseAsset>>? {
        return try {
            val root = json.parseToJsonElement(body).jsonObject
            val tag = root["tag_name"]?.jsonPrimitive?.content?.removePrefix("v")
            if (tag.isNullOrBlank()) return null
            val assets = root["assets"]?.jsonArray?.mapNotNull { el ->
                val obj = el.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val url = obj["browser_download_url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val digest = obj["digest"]?.jsonPrimitive?.content
                    ?.removePrefix("sha256:")?.takeIf { it.isNotBlank() }
                ReleaseAsset(name, url, size, digest)
            } ?: emptyList()
            tag to assets
        } catch (t: Throwable) {
            null
        }
    }

    /** [UpdateLookup.Failed] is a network/parse error — not "already up to date". */
    suspend fun lookup(preferredAbis: List<String>): UpdateLookup = withContext(Dispatchers.IO) {
        val body = httpGet(API) ?: return@withContext UpdateLookup.Failed
        val (version, assets) = parseRelease(body) ?: return@withContext UpdateLookup.Failed
        if (VersionCompare.compare(version, CURRENT_VERSION) <= 0) return@withContext UpdateLookup.UpToDate
        val asset = selectAsset(assets, preferredAbis) ?: return@withContext UpdateLookup.Failed
        UpdateLookup.Update(ReleaseInfo(version, asset, parseReleaseNotes(body)))
    }

    fun parseReleaseNotes(body: String): String = try {
        json.parseToJsonElement(body).jsonObject["body"]?.jsonPrimitive?.content ?: ""
    } catch (t: Throwable) {
        ""
    }

    fun sha256Hex(file: File): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (t: Throwable) {
        null
    }

    fun cleanupOldUpdates(context: Context, keepVersion: String? = null) {
        try {
            val dir = File(context.cacheDir, "updates")
            dir.listFiles()?.forEach { file ->
                if (keepVersion == null || file.name != "pulse-$keepVersion.apk") file.delete()
            }
        } catch (t: Throwable) {
            // Cleanup is best-effort; a stale cache file is harmless.
        }
    }

    suspend fun fetchLatestVersion(): String? = withContext(Dispatchers.IO) {
        val body = httpGet(API) ?: return@withContext null
        parseRelease(body)?.first
    }

    private fun httpGet(url: String): String? {
        return try {
            val conn = openFollowingRedirects(url)
            try {
                if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().readText()
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Download sources in order: GitHub direct first, then public
     * GitHub download mirrors (gh-proxy style: mirror prefix + full
     * GitHub URL). Release downloads crawl or stall from some regions;
     * mirrors relay through a CDN edge. A mirror is never trusted —
     * the SHA-256 from the official GitHub API metadata must match
     * before install, and metadata itself is never mirrored.
     */
    fun downloadSources(assetUrl: String): List<String> = listOf(
        assetUrl,
        "https://gh-proxy.com/$assetUrl",
        "https://ghfast.top/$assetUrl",
    )

    /** Follow GitHub's 302s manually: HttpURLConnection can return the release HTML page instead of the APK. */
    private fun openFollowingRedirects(url: String, rangeFrom: Long = 0L): HttpURLConnection {
        var current = url
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
            if (rangeFrom > 0) conn.setRequestProperty("Range", "bytes=$rangeFrom-")
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("redirect without location")
                val next = resolveRedirect(current, location)
                if (!redirectAllowed(current, next)) {
                    throw IllegalStateException("redirect downgrades https to http")
                }
                current = next
            } else {
                return conn
            }
        }
        throw IllegalStateException("too many redirects")
    }

    fun updateFile(context: Context, version: String): File =
        File(File(context.cacheDir, "updates").apply { mkdirs() }, "pulse-$version.apk")

    suspend fun download(context: Context, info: ReleaseInfo, onProgress: (Int) -> Unit): File? =
        withContext(Dispatchers.IO) {
            val target = updateFile(context, info.version)
            val partial = File(target.parentFile, target.name + ".part")
            try {
                val total = info.asset.sizeBytes
                if (target.exists() && looksLikeApk(target)) {
                    val expectedSha = info.asset.sha256
                    val shaMatches = if (expectedSha.isNullOrBlank()) {
                        null
                    } else {
                        sha256Hex(target) == expectedSha.lowercase()
                    }
                    if (existingTargetValid(target.length(), total, shaMatches)) {
                        return@withContext target
                    }
                    target.delete()
                }
                if (total > 0 && partial.length() > total) partial.delete()
                // Try each source in turn, resuming from the partial
                // file via Range. A source that crawls (<256 KB in its
                // first 8 s) or stalls is abandoned for the next one
                // instead of holding the update hostage; the last
                // source gets no speed cutoff.
                val sources = downloadSources(info.asset.url)
                var complete = total > 0 && partial.length() == total
                for ((index, source) in sources.withIndex()) {
                    if (complete) break
                    val lastSource = index == sources.lastIndex
                    try {
                        val offset = if (partial.exists()) partial.length() else 0L
                        val conn = openFollowingRedirects(source, offset)
                        try {
                            val code = conn.responseCode
                            if (code != 200 && code != 206) continue
                            val append = code == 206 && offset > 0
                            if (!append && offset > 0) partial.delete()
                            var downloaded = if (append) offset else 0L
                            var windowAt = System.currentTimeMillis()
                            var windowBytes = downloaded
                            conn.inputStream.use { input ->
                                java.io.FileOutputStream(partial, append).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        // Blocking reads ignore coroutine
                                        // cancellation; check per chunk so
                                        // Cancel actually stops the download.
                                        kotlinx.coroutines.currentCoroutineContext()
                                            .ensureActive()
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        output.write(buffer, 0, read)
                                        downloaded += read
                                        if (downloadExceeded(total, downloaded)) {
                                            throw IllegalStateException(
                                                "download larger than release metadata",
                                            )
                                        }
                                        if (total > 0) {
                                            onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                                        }
                                        if (!lastSource &&
                                            System.currentTimeMillis() - windowAt > 8_000
                                        ) {
                                            if (downloaded - windowBytes < 256 * 1024) break
                                            windowAt = System.currentTimeMillis()
                                            windowBytes = downloaded
                                        }
                                    }
                                }
                            }
                        } finally {
                            conn.disconnect()
                        }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        if (downloadExceeded(total, partial.length())) partial.delete()
                        // Fall through to the next source, keeping the partial.
                    }
                    complete = if (total > 0) {
                        partial.length() == total
                    } else {
                        partial.length() > 0 && looksLikeApk(partial)
                    }
                }
                if (!complete || !looksLikeApk(partial)) return@withContext null
                val expected = info.asset.sha256
                if (!expected.isNullOrBlank() && sha256Hex(partial) != expected.lowercase()) {
                    partial.delete()
                    return@withContext null
                }
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                target
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                null
            }
        }

    private fun looksLikeApk(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        val header = ByteArray(4)
        return try {
            file.inputStream().use { input -> input.read(header) == 4 && looksLikeApk(header) }
        } catch (t: Throwable) {
            false
        }
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun installIntent(context: Context, file: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(context, "dev.pulse.kmp.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val handlers = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        for (handler in handlers) {
            context.grantUriPermission(
                handler.activityInfo.packageName,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        return intent
    }

    fun unknownSourcesSettingsIntent(context: Context): Intent =
        Intent(
            AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
