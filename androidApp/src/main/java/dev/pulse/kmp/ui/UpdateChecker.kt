package dev.pulse.kmp.ui

import android.content.Context
import dev.pulse.kmp.data.VersionCompare

/** Startup update hint: throttled, cached GitHub release check. Download/install lives in [Updater]. */
object UpdateChecker {

    val CURRENT_VERSION: String get() = Updater.CURRENT_VERSION
    private const val UPDATE_CHECK_PREFS_NAME = "pulse_update_check"
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    fun hintVersion(latest: String?, dismissed: String?): String? {
        if (latest.isNullOrBlank()) return null
        if (VersionCompare.compare(latest, CURRENT_VERSION) <= 0) return null
        if (!dismissed.isNullOrBlank() && VersionCompare.compare(dismissed, latest) >= 0) return null
        return latest
    }

    fun ignoredVersion(context: Context): String? =
        context.getSharedPreferences(UPDATE_CHECK_PREFS_NAME, Context.MODE_PRIVATE).getString("dismissed", null)

    fun dismiss(context: Context, version: String) {
        context.getSharedPreferences(UPDATE_CHECK_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString("dismissed", version).apply()
    }

    /** The version to hint about, or null. Never throws. */
    suspend fun check(context: Context): String? {
        val prefs = context.getSharedPreferences(UPDATE_CHECK_PREFS_NAME, Context.MODE_PRIVATE)
        val dismissed = prefs.getString("dismissed", null)
        val lastCheckedAtMs = prefs.getLong("checkedAt", 0L)
        val cached = prefs.getString("latest", null)
        if (System.currentTimeMillis() - lastCheckedAtMs < CHECK_INTERVAL_MS && lastCheckedAtMs > 0L) {
            return hintVersion(cached, dismissed)
        }
        val latest = Updater.fetchLatestVersion()
        if (latest == null) return hintVersion(cached, dismissed)
        prefs.edit()
            .putLong("checkedAt", System.currentTimeMillis())
            .putString("latest", latest)
            .apply()
        return hintVersion(latest, dismissed)
    }
}
