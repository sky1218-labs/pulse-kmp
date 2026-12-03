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
            assertNull(HapticPolicy.resolve(kind, enabled = false), "kind=$kind")
        }
    }

    @Test
    fun enabledResolvesKindUnchanged() {
        for (kind in HapticKind.entries) {
            assertEquals(kind, HapticPolicy.resolve(kind, enabled = true), "kind=$kind")
        }
    }

    @Test
    fun toggleKindFollowsNewState() {
        assertEquals(HapticKind.TOGGLE_ON, HapticPolicy.toggleKind(nowOn = true))
        assertEquals(HapticKind.TOGGLE_OFF, HapticPolicy.toggleKind(nowOn = false))
    }
}
