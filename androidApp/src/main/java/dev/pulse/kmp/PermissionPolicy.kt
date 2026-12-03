package dev.pulse.kmp

/** Pure decision logic for runtime-permission auto-requests (docs/DECISIONS.md (t)). */
object PermissionPolicy {

    /** Asked before + no rationale left = the system dialog will not show again. */
    fun isPermanentlyDenied(askedBefore: Boolean, shouldShowRationale: Boolean): Boolean =
        askedBefore && !shouldShowRationale

    /** Auto-ask audio on launch while missing, unless permanently denied (dialog would never appear). */
    fun shouldAutoRequestAudio(
        granted: Boolean,
        askedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): Boolean = !granted && !isPermanentlyDenied(askedBefore, shouldShowRationale)

    /** Notifications: auto-ask exactly once; after a denial only the Settings row re-requests. */
    fun shouldAutoRequestNotification(
        sdkInt: Int,
        granted: Boolean,
        askedBefore: Boolean,
    ): Boolean = sdkInt >= 33 && !granted && !askedBefore

    enum class SettingsAction { REQUEST_DIALOG, OPEN_SYSTEM_SETTINGS }

    /** Settings-row action: dialog while still possible, otherwise system settings. */
    fun settingsAction(
        askedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): SettingsAction =
        if (!askedBefore || shouldShowRationale) SettingsAction.REQUEST_DIALOG
        else SettingsAction.OPEN_SYSTEM_SETTINGS
}
