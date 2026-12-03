package dev.pulse.kmp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permission auto-request policy (docs/DECISIONS.md (t)). The upgrade
 * case matters most: v1.0.5 wrote its "asked" flag BEFORE launching
 * the dialog under the old key `notificationPermissionAsked`, so an
 * upgrader could be stuck never-asked-but-flagged. v1.0.6 reads the
 * new key only — these tests pin that an upgrader with no V2 flag is
 * auto-asked exactly once.
 */
class PermissionPolicyTest {

    // --- Notification auto-request ---

    @Test
    fun freshInstallAutoAsksNotification() {
        assertTrue(PermissionPolicy.shouldAutoRequestNotification(34, granted = false, askedBefore = false))
    }

    @Test
    fun upgradeFromV105AutoAsksNotificationOnce() {
        // v1.0.5's old flag may be set, but the V2 flag is not: ask.
        assertTrue(PermissionPolicy.shouldAutoRequestNotification(34, granted = false, askedBefore = false))
        // After that one ask (denied), never auto-ask again.
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(34, granted = false, askedBefore = true))
    }

    @Test
    fun grantedNotificationNeverAutoAsks() {
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(34, granted = true, askedBefore = false))
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(34, granted = true, askedBefore = true))
    }

    @Test
    fun preAndroid13NeverAsksNotification() {
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(32, granted = false, askedBefore = false))
        assertFalse(PermissionPolicy.shouldAutoRequestNotification(24, granted = false, askedBefore = false))
    }

    // --- Audio auto-request ---

    @Test
    fun freshInstallAutoAsksAudio() {
        assertTrue(PermissionPolicy.shouldAutoRequestAudio(granted = false, askedBefore = false, shouldShowRationale = false))
    }

    @Test
    fun deniedOnceWithRationaleStillAutoAsksAudio() {
        assertTrue(PermissionPolicy.shouldAutoRequestAudio(granted = false, askedBefore = true, shouldShowRationale = true))
    }

    @Test
    fun permanentlyDeniedAudioIsNotBombarded() {
        assertFalse(PermissionPolicy.shouldAutoRequestAudio(granted = false, askedBefore = true, shouldShowRationale = false))
    }

    @Test
    fun grantedAudioNeverAutoAsks() {
        assertFalse(PermissionPolicy.shouldAutoRequestAudio(granted = true, askedBefore = true, shouldShowRationale = false))
    }

    // --- Settings row action ---

    @Test
    fun settingsRowRequestsDialogWhenNeverAsked() {
        assertEquals(
            PermissionPolicy.SettingsAction.REQUEST_DIALOG,
            PermissionPolicy.settingsAction(askedBefore = false, shouldShowRationale = false),
        )
    }

    @Test
    fun settingsRowRequestsDialogWhenRationaleAvailable() {
        assertEquals(
            PermissionPolicy.SettingsAction.REQUEST_DIALOG,
            PermissionPolicy.settingsAction(askedBefore = true, shouldShowRationale = true),
        )
    }

    @Test
    fun settingsRowOpensSystemSettingsWhenPermanentlyDenied() {
        assertEquals(
            PermissionPolicy.SettingsAction.OPEN_SYSTEM_SETTINGS,
            PermissionPolicy.settingsAction(askedBefore = true, shouldShowRationale = false),
        )
    }

    @Test
    fun permanentDenialDefinition() {
        assertTrue(PermissionPolicy.isPermanentlyDenied(askedBefore = true, shouldShowRationale = false))
        assertFalse(PermissionPolicy.isPermanentlyDenied(askedBefore = false, shouldShowRationale = false))
        assertFalse(PermissionPolicy.isPermanentlyDenied(askedBefore = true, shouldShowRationale = true))
    }
}
