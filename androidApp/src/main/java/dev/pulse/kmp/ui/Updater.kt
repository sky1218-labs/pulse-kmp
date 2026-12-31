package dev.pulse.kmp.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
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
    private const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/sky1218-labs/pulse-kmp/releases/latest"
    private const val BUFFER_SIZE_BYTES = 64 * 1024
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5
    private const val SLOW_SOURCE_WINDOW_MS = 8_000L
    private const val SLOW_SOURCE_MIN_BYTES = 256 * 1024
    private const val MAX_DOWNLOAD_BYTES = 200L * 1024 * 1024
    private const val MAX_HTTP_BODY_BYTES = 2L * 1024 * 1024
    private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val userAgent: String get() = "Pulse/$CURRENT_VERSION (Android)"
    private val json = Json { ignoreUnknownKeys = true }

    /** Pick the install asset: release APK for preferred ABI first; debug/AAB never win. */
    fun selectAsset(
        assets: List<ReleaseAsset>,
        preferredAbis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
    ): ReleaseAsset? {
        val apks = assets.filter {
            val lowerName = it.name.lowercase()
            lowerName.endsWith(".apk") && !lowerName.contains("debug")
        }
        for (abi in preferredAbis) {
            apks.firstOrNull { it.name.contains(abi, ignoreCase = true) }?.let { return it }
        }
        // Fallback is universal-only: an APK for another ABI must never be
        // offered to a device that cannot install it.
        return apks.firstOrNull { asset ->
            val lowerName = asset.name.lowercase()
            lowerName.contains("universal") && KNOWN_ABIS.none { lowerName.contains(it) }
        }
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
     * Reuse a downloaded APK only if size and SHA-256 both match the metadata.
     * Without a digest there is nothing to verify a cached file against, so it
     * is never reused; the fresh download then comes from GitHub directly.
     */
    fun existingTargetValid(
        fileSizeBytes: Long,
        expectedSizeBytes: Long,
        sha256Matches: Boolean?,
    ): Boolean {
        if (fileSizeBytes <= 0L) return false
        if (expectedSizeBytes <= 0L || fileSizeBytes != expectedSizeBytes) return false
        return sha256Matches == true
    }

    /** Pure install precheck: same package, newer versionCode, identical signing certificates. */
    fun archiveMatchesInstalled(
        archivePackageName: String?,
        installedPackageName: String,
        archiveVersionCode: Long,
        installedVersionCode: Long,
        archiveCertificateDigests: Set<String>,
        installedCertificateDigests: Set<String>,
    ): Boolean =
        archivePackageName == installedPackageName &&
            archiveVersionCode > installedVersionCode &&
            archiveCertificateDigests.isNotEmpty() &&
            archiveCertificateDigests == installedCertificateDigests

    fun parseRelease(body: String): Pair<String, List<ReleaseAsset>>? {
        return try {
            val root = json.parseToJsonElement(body).jsonObject
            val tag = root["tag_name"]?.jsonPrimitive?.content?.removePrefix("v")
            if (tag.isNullOrBlank()) return null
            val assets = root["assets"]?.jsonArray?.mapNotNull { element ->
                val obj = element.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val url = obj["browser_download_url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val sizeBytes = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val digest = obj["digest"]?.jsonPrimitive?.content
                    ?.removePrefix("sha256:")?.takeIf { it.isNotBlank() }
                ReleaseAsset(name, url, sizeBytes, digest)
            } ?: emptyList()
            tag to assets
        } catch (error: Throwable) {
            null
        }
    }

    /** [UpdateLookup.Failed] is a network/parse error — not "already up to date". */
    suspend fun lookup(preferredAbis: List<String>): UpdateLookup = withContext(Dispatchers.IO) {
        val body = httpGet(LATEST_RELEASE_API_URL) ?: return@withContext UpdateLookup.Failed
        val (version, assets) = parseRelease(body) ?: return@withContext UpdateLookup.Failed
        if (VersionCompare.compare(version, CURRENT_VERSION) <= 0) return@withContext UpdateLookup.UpToDate
        val asset = selectAsset(assets, preferredAbis) ?: return@withContext UpdateLookup.Failed
        // Unknown or implausible size: nothing bounds the download, so refuse it.
        if (asset.sizeBytes <= 0L || asset.sizeBytes > MAX_DOWNLOAD_BYTES) {
            return@withContext UpdateLookup.Failed
        }
        UpdateLookup.Update(ReleaseInfo(version, asset, parseReleaseNotes(body)))
    }

    fun parseReleaseNotes(body: String): String = try {
        json.parseToJsonElement(body).jsonObject["body"]?.jsonPrimitive?.content ?: ""
    } catch (error: Throwable) {
        ""
    }

    fun sha256Hex(file: File): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (error: Throwable) {
        null
    }

    fun cleanupOldUpdates(context: Context, keepVersion: String? = null) {
        try {
            val updatesDir = File(context.cacheDir, "updates")
            updatesDir.listFiles()?.forEach { file ->
                if (keepVersion == null || file.name != "pulse-$keepVersion.apk") file.delete()
            }
        } catch (error: Throwable) {
            // Cleanup is best-effort; a stale cache file is harmless.
        }
    }

    suspend fun fetchLatestVersion(): String? = withContext(Dispatchers.IO) {
        val body = httpGet(LATEST_RELEASE_API_URL) ?: return@withContext null
        parseRelease(body)?.first
    }

    private fun httpGet(url: String): String? {
        return try {
            val connection = openFollowingRedirects(url)
            try {
                if (connection.responseCode != 200) {
                    null
                } else {
                    // Release metadata is small; cap the body so a hostile or
                    // broken endpoint cannot exhaust memory with readText().
                    val bodyBytes = java.io.ByteArrayOutputStream()
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(BUFFER_SIZE_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (bodyBytes.size().toLong() + read > MAX_HTTP_BODY_BYTES) return null
                            bodyBytes.write(buffer, 0, read)
                        }
                    }
                    bodyBytes.toString(Charsets.UTF_8.name())
                }
            } finally {
                connection.disconnect()
            }
        } catch (error: Throwable) {
            null
        }
    }

    /**
     * GitHub direct first, then public mirrors (prefix + full GitHub URL) for
     * regions where downloads stall. Mirrors are never trusted, so they are
     * only offered when official API metadata carries a SHA-256 to verify
     * against; without a digest the download stays on GitHub direct.
     */
    fun downloadSources(assetUrl: String, expectedSha256: String?): List<String> =
        if (expectedSha256.isNullOrBlank()) {
            listOf(assetUrl)
        } else {
            listOf(
                assetUrl,
                "https://gh-proxy.com/$assetUrl",
                "https://ghfast.top/$assetUrl",
            )
        }

    /** Follow GitHub's 302s manually: HttpURLConnection can return the release HTML page instead of the APK. */
    private fun openFollowingRedirects(url: String, rangeFrom: Long = 0L): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS) {
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
            if (rangeFrom > 0) connection.setRequestProperty("Range", "bytes=$rangeFrom-")
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            val responseCode = connection.responseCode
            if (responseCode in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("redirect without location")
                val next = resolveRedirect(current, location)
                if (!redirectAllowed(current, next)) {
                    throw IllegalStateException("redirect downgrades https to http")
                }
                current = next
            } else {
                return connection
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
                val totalBytes = info.asset.sizeBytes
                if (totalBytes <= 0L || totalBytes > MAX_DOWNLOAD_BYTES) return@withContext null
                if (target.exists() && looksLikeApk(target)) {
                    val expectedSha256 = info.asset.sha256
                    val shaMatches = if (expectedSha256.isNullOrBlank()) {
                        null
                    } else {
                        sha256Hex(target) == expectedSha256.lowercase()
                    }
                    if (existingTargetValid(target.length(), totalBytes, shaMatches)) {
                        if (isInstallableArchive(context, target)) return@withContext target
                        target.delete()
                        return@withContext null
                    }
                    target.delete()
                }
                if (partial.length() > totalBytes) partial.delete()
                // Without a digest a leftover partial cannot be verified and
                // may hold mirror bytes; restart from GitHub direct instead.
                if (info.asset.sha256.isNullOrBlank()) partial.delete()
                // Try each source in turn, resuming via Range; a crawling or
                // stalled source is abandoned for the next (last source exempt).
                val sources = downloadSources(info.asset.url, info.asset.sha256)
                var isComplete = partial.length() == totalBytes
                for ((index, source) in sources.withIndex()) {
                    if (isComplete) break
                    val isLastSource = index == sources.lastIndex
                    try {
                        val offset = if (partial.exists()) partial.length() else 0L
                        val connection = openFollowingRedirects(source, offset)
                        try {
                            val responseCode = connection.responseCode
                            if (responseCode != 200 && responseCode != 206) continue
                            val isAppend = responseCode == 206 && offset > 0
                            if (!isAppend && offset > 0) partial.delete()
                            var downloadedBytes = if (isAppend) offset else 0L
                            var windowStartedAtMs = System.currentTimeMillis()
                            var windowStartBytes = downloadedBytes
                            connection.inputStream.use { input ->
                                java.io.FileOutputStream(partial, isAppend).use { output ->
                                    val buffer = ByteArray(BUFFER_SIZE_BYTES)
                                    while (true) {
                                        // Blocking reads ignore cancellation; check per chunk so Cancel stops the download.
                                        kotlinx.coroutines.currentCoroutineContext()
                                            .ensureActive()
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        output.write(buffer, 0, read)
                                        downloadedBytes += read
                                        if (downloadedBytes > MAX_DOWNLOAD_BYTES ||
                                            downloadExceeded(totalBytes, downloadedBytes)
                                        ) {
                                            throw IllegalStateException(
                                                "download larger than release metadata",
                                            )
                                        }
                                        onProgress(((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100))
                                        if (!isLastSource &&
                                            System.currentTimeMillis() - windowStartedAtMs > SLOW_SOURCE_WINDOW_MS
                                        ) {
                                            if (downloadedBytes - windowStartBytes < SLOW_SOURCE_MIN_BYTES) break
                                            windowStartedAtMs = System.currentTimeMillis()
                                            windowStartBytes = downloadedBytes
                                        }
                                    }
                                }
                            }
                        } finally {
                            connection.disconnect()
                        }
                    } catch (error: Throwable) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        if (partial.length() > MAX_DOWNLOAD_BYTES ||
                            downloadExceeded(totalBytes, partial.length())
                        ) {
                            partial.delete()
                        }
                        // Fall through to the next source, keeping the partial.
                    }
                    isComplete = partial.length() == totalBytes
                }
                if (!isComplete || !looksLikeApk(partial)) return@withContext null
                val expectedSha256 = info.asset.sha256
                if (!expectedSha256.isNullOrBlank() && sha256Hex(partial) != expectedSha256.lowercase()) {
                    partial.delete()
                    return@withContext null
                }
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                // Last gate before the installer: package, versionCode and
                // signing certificate must match this app, digest or not.
                if (!isInstallableArchive(context, target)) {
                    target.delete()
                    return@withContext null
                }
                target
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                null
            }
        }

    private fun looksLikeApk(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        val header = ByteArray(4)
        return try {
            file.inputStream().use { input -> input.read(header) == 4 && looksLikeApk(header) }
        } catch (error: Throwable) {
            false
        }
    }

    /**
     * Verify a downloaded APK really is a newer build of this app signed with
     * the same certificate, instead of trusting size/digest alone.
     */
    @Suppress("DEPRECATION")
    fun isInstallableArchive(context: Context, file: File): Boolean {
        return try {
            val packageManager = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= 28) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val archiveInfo = packageManager.getPackageArchiveInfo(file.absolutePath, flags)
                ?: return false
            val installedInfo = packageManager.getPackageInfo(context.packageName, flags)
            archiveMatchesInstalled(
                archivePackageName = archiveInfo.packageName,
                installedPackageName = context.packageName,
                archiveVersionCode = versionCodeOf(archiveInfo),
                installedVersionCode = versionCodeOf(installedInfo),
                archiveCertificateDigests = certificateDigestsOf(archiveInfo),
                installedCertificateDigests = certificateDigestsOf(installedInfo),
            )
        } catch (error: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(packageInfo: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.longVersionCode
        } else {
            packageInfo.versionCode.toLong()
        }

    @Suppress("DEPRECATION")
    private fun certificateDigestsOf(packageInfo: PackageInfo): Set<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.signingInfo?.apkContentsSigners
        } else {
            packageInfo.signatures
        }
        return signatures.orEmpty().map { signature ->
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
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
