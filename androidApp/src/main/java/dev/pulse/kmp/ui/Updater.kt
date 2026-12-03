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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One downloadable asset from a GitHub release. */
data class ReleaseAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    /** SHA-256 hex from the GitHub API `digest` field, when provided. */
    val sha256: String? = null,
)

/** A newer release with the APK this device should install. */
data class ReleaseInfo(val version: String, val asset: ReleaseAsset, val notes: String = "")

sealed interface UpdateLookup {
    data class Update(val info: ReleaseInfo) : UpdateLookup
    data object UpToDate : UpdateLookup
    data object Failed : UpdateLookup
}

/**
 * In-app updates: fetch the latest GitHub release, pick the APK built
 * for this device's ABI, download it inside the app, and hand it to the
 * system installer. (Android always shows its own install confirmation
 * for sideloaded updates — no app can skip that without device-owner
 * privileges — but nothing ever opens a browser.)
 */
object Updater {

    val CURRENT_VERSION: String get() = BuildConfig.VERSION_NAME
    private const val API = "https://api.github.com/repos/sky1218-labs/pulse-kmp/releases/latest"
    private val userAgent: String get() = "Pulse/$CURRENT_VERSION (Android)"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Pick the asset this device should install: a release-signed APK
     * for arm64-v8a first, then armeabi-v7a, then any non-debug APK.
     * AAB bundles and debug-signed fallbacks never win over a proper APK.
     */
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

    /** Parse a GitHub release JSON body into (version, assets). Pure. */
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

    /**
     * Latest release compared with this build. [UpdateLookup.Failed] is a
     * network or parse error — it is not "already up to date".
     */
    suspend fun lookup(preferredAbis: List<String>): UpdateLookup = withContext(Dispatchers.IO) {
        val body = httpGet(API) ?: return@withContext UpdateLookup.Failed
        val (version, assets) = parseRelease(body) ?: return@withContext UpdateLookup.Failed
        if (VersionCompare.compare(version, CURRENT_VERSION) <= 0) return@withContext UpdateLookup.UpToDate
        val asset = selectAsset(assets, preferredAbis) ?: return@withContext UpdateLookup.Failed
        UpdateLookup.Update(ReleaseInfo(version, asset, parseReleaseNotes(body)))
    }

    /** Release-notes body from a GitHub release JSON payload ("" when absent). */
    fun parseReleaseNotes(body: String): String = try {
        json.parseToJsonElement(body).jsonObject["body"]?.jsonPrimitive?.content ?: ""
    } catch (t: Throwable) {
        ""
    }

    /** SHA-256 of [file] as lowercase hex (download verification). */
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

    /** Delete cached update APKs except [keepVersion]'s (post-install cleanup). */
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

    /** The latest version tag regardless of newness (the startup hint). */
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
     * GitHub release downloads answer 302 to a CDN host. Android's
     * HttpURLConnection drops some of those redirects and the body that
     * comes back is the release HTML page — installing that opens a browser.
     */
    private fun openFollowingRedirects(url: String): HttpURLConnection {
        var current = url
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("redirect without location")
                current = resolveRedirect(current, location)
            } else {
                return conn
            }
        }
        throw IllegalStateException("too many redirects")
    }

    fun updateFile(context: Context, version: String): File =
        File(File(context.cacheDir, "updates").apply { mkdirs() }, "pulse-$version.apk")

    /** Download the APK into the app cache, reporting 0..100 progress. */
    suspend fun download(context: Context, info: ReleaseInfo, onProgress: (Int) -> Unit): File? =
        withContext(Dispatchers.IO) {
            val target = updateFile(context, info.version)
            val partial = File(target.parentFile, target.name + ".part")
            try {
                if (target.exists() && target.length() > 0L && looksLikeApk(target)) return@withContext target
                val conn = openFollowingRedirects(info.asset.url)
                try {
                    if (conn.responseCode != 200) return@withContext null
                    val total = if (info.asset.sizeBytes > 0) info.asset.sizeBytes else conn.contentLength.toLong()
                    conn.inputStream.use { input ->
                        partial.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var downloaded = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                if (total > 0) onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                    if (!looksLikeApk(partial) || (total > 0 && partial.length() != total)) {
                        partial.delete()
                        return@withContext null
                    }
                    // Verify the published SHA-256 when the release provides one.
                    val expected = info.asset.sha256
                    if (!expected.isNullOrBlank() && sha256Hex(partial) != expected.lowercase()) {
                        partial.delete()
                        return@withContext null
                    }
                } finally {
                    conn.disconnect()
                }
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                target
            } catch (t: Throwable) {
                partial.delete()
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
