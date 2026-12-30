package dev.pulse.kmp

import dev.pulse.kmp.ui.HapticKind
import dev.pulse.kmp.ui.HapticPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HapticPolicyTest {

    @Test
    fun disabledResolvesEveryKindToNull() {
        for (kind in HapticKind.entries) {
            assertNull(HapticPolicy.resolveIfEnabled(kind, isEnabled = false), "kind=$kind")
        }
    }

    @Test
    fun enabledResolvesKindUnchanged() {
        for (kind in HapticKind.entries) {
            assertEquals(kind, HapticPolicy.resolveIfEnabled(kind, isEnabled = true), "kind=$kind")
        }
    }

    @Test
    fun kindForToggleStateFollowsNewState() {
        assertEquals(HapticKind.TOGGLE_ON, HapticPolicy.kindForToggleState(isNowOn = true))
        assertEquals(HapticKind.TOGGLE_OFF, HapticPolicy.kindForToggleState(isNowOn = false))
    }
}
