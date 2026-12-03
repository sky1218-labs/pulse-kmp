package dev.pulse.kmp

/**
 * Pure decision logic for runtime-permission auto-requests
 * (docs/DECISIONS.md (t)).
 *
 * Rules, per Android's permission guidance:
 * - On launch, auto-request every missing permission the app needs —
 *   but never bombard: once the user has denied a permission, launch
 *   must not pop the dialog again on every start. Re-requests happen
 *   from the Settings row instead.
 * - A permission is "permanently denied" when it was asked before and
 *   the system no longer shows rationale; the only path left is the
 *   system settings page.
 * - POST_NOTIFICATIONS only exists as a runtime permission on API 33+.
 */
object PermissionPolicy {

    /** Asked before + no rationale left = the system dialog will not show again. */
    fun isPermanentlyDenied(askedBefore: Boolean, shouldShowRationale: Boolean): Boolean =
        askedBefore && !shouldShowRationale

    /**
     * Audio (READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE): auto-ask on
     * launch while missing, unless permanently denied (the dialog
     * would never appear; the Library re-grant entry guides instead).
     */
    fun shouldAutoRequestAudio(
        granted: Boolean,
        askedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): Boolean = !granted && !isPermanentlyDenied(askedBefore, shouldShowRationale)

    /**
     * Notifications: auto-ask exactly once (first launch, or the first
     * launch after upgrading from a build that never asked). After a
     * denial, only the Settings row re-requests.
     */
    fun shouldAutoRequestNotification(
        sdkInt: Int,
        granted: Boolean,
        askedBefore: Boolean,
    ): Boolean = sdkInt >= 33 && !granted && !askedBefore

    enum class SettingsAction { REQUEST_DIALOG, OPEN_SYSTEM_SETTINGS }

    /**
     * What a Settings row tap should do for a missing permission:
     * show the system dialog while that is still possible (never
     * asked, or rationale available), otherwise open system settings.
     */
    fun settingsAction(
        askedBefore: Boolean,
        shouldShowRationale: Boolean,
    ): SettingsAction =
        if (!askedBefore || shouldShowRationale) SettingsAction.REQUEST_DIALOG
        else SettingsAction.OPEN_SYSTEM_SETTINGS
}
