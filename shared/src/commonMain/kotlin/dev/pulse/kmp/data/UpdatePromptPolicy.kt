package dev.pulse.kmp.data

/**
 * When an available update may prompt (docs/DECISIONS.md (aj)).
 * Automatic checks stay silent for a version the user chose to ignore;
 * a manual check always shows the result because the user asked.
 * The next newer version prompts again.
 */
object UpdatePromptPolicy {

    fun shouldPrompt(
        latest: String?,
        current: String,
        ignoredVersion: String?,
        interactive: Boolean,
    ): Boolean {
        if (latest.isNullOrBlank()) return false
        if (VersionCompare.compare(latest, current) <= 0) return false
        if (interactive) return true
        if (!ignoredVersion.isNullOrBlank() &&
            VersionCompare.compare(ignoredVersion, latest) >= 0
        ) {
            return false
        }
        return true
    }
}
