package dev.pulse.kmp

/** Pure runtime-permission auto-request decisions (DECISIONS (t)). */
object PermissionPolicy {

    fun isPermanentlyDenied(hasAskedBefore: Boolean, shouldShowRationale: Boolean): Boolean =
        hasAskedBefore && !shouldShowRationale

    // Permanently denied means the dialog would never appear.
    fun shouldAutoRequestAudio(
        isGranted: Boolean,
        hasAskedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): Boolean = !isGranted && !isPermanentlyDenied(hasAskedBefore, shouldShowRationale)

    // Auto-ask once; after a denial only the Settings row re-requests.
    fun shouldAutoRequestNotification(
        sdkInt: Int,
        isGranted: Boolean,
        hasAskedBefore: Boolean,
    ): Boolean = sdkInt >= 33 && !isGranted && !hasAskedBefore

    enum class SettingsAction { REQUEST_DIALOG, OPEN_SYSTEM_SETTINGS }

    fun settingsAction(
        hasAskedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): SettingsAction =
        if (!hasAskedBefore || shouldShowRationale) SettingsAction.REQUEST_DIALOG
        else SettingsAction.OPEN_SYSTEM_SETTINGS
}
