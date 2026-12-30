package dev.pulse.kmp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto-request policy (DECISIONS (t)): an unasked permission is auto-asked once. */
class PermissionPolicyTest {

    @Test
    fun freshInstallAutoAsksNotification() {
        assertTrue(PermissionPolicy.shouldAutoRequestNotification(34, isGranted = false, hasAskedBefore = false))
    }

    @Test
    fun unaskedNotificationAutoAsksOnlyOnce() {
        assertTrue(PermissionPolicy.shouldAutoRequestNotification(34, isGranted = false, hasAskedBefore = false))
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(34, isGranted = false, hasAskedBefore = true))
    }

    @Test
    fun grantedNotificationNeverAutoAsks() {
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(34, isGranted = true, hasAskedBefore = false))
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(34, isGranted = true, hasAskedBefore = true))
    }

    @Test
    fun notificationNeverAutoAsksBeforeAndroid13() {
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(32, isGranted = false, hasAskedBefore = false))
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(24, isGranted = false, hasAskedBefore = false))
    }

    @Test
    fun freshInstallAutoAsksAudio() {
        assertTrue(PermissionPolicy.shouldAutoRequestAudio(isGranted = false, hasAskedBefore = false, shouldShowRationale = false))
    }

    @Test
    fun deniedOnceWithRationaleStillAutoAsksAudio() {
        assertTrue(PermissionPolicy.shouldAutoRequestAudio(isGranted = false, hasAskedBefore = true, shouldShowRationale = true))
    }

    @Test
    fun permanentlyDeniedAudioNeverAutoAsks() {
        assertFalse(PermissionPolicy.shouldAutoRequestAudio(isGranted = false, hasAskedBefore = true, shouldShowRationale = false))
    }

    @Test
    fun grantedAudioNeverAutoAsks() {
        assertFalse(PermissionPolicy.shouldAutoRequestAudio(isGranted = true, hasAskedBefore = true, shouldShowRationale = false))
    }

    @Test
    fun settingsRowRequestsDialogWhenNeverAsked() {
        assertEquals(
            PermissionPolicy.SettingsAction.REQUEST_DIALOG,
            PermissionPolicy.settingsAction(hasAskedBefore = false, shouldShowRationale = false),
        )
    }

    @Test
    fun settingsRowRequestsDialogWhenRationaleAvailable() {
        assertEquals(
            PermissionPolicy.SettingsAction.REQUEST_DIALOG,
            PermissionPolicy.settingsAction(hasAskedBefore = true, shouldShowRationale = true),
        )
    }

    @Test
    fun settingsRowOpensSystemSettingsWhenPermanentlyDenied() {
        assertEquals(
            PermissionPolicy.SettingsAction.OPEN_SYSTEM_SETTINGS,
            PermissionPolicy.settingsAction(hasAskedBefore = true, shouldShowRationale = false),
        )
    }

    @Test
    fun permanentDenialRequiresAskedAndNoRationale() {
        assertTrue(PermissionPolicy.isPermanentlyDenied(hasAskedBefore = true, shouldShowRationale = false))
        assertFalse(PermissionPolicy.isPermanentlyDenied(hasAskedBefore = false, shouldShowRationale = false))
        assertFalse(PermissionPolicy.isPermanentlyDenied(hasAskedBefore = true, shouldShowRationale = true))
    }
}
