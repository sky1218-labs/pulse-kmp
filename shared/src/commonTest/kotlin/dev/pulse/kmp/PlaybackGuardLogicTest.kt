package dev.pulse.kmp

import dev.pulse.kmp.data.PlaybackGuardLogic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackGuardLogicTest {

    @Test
    fun clampedSkipMsKeepsValidSeconds() {
        assertEquals(1_000L, PlaybackGuardLogic.clampedSkipMs(1))
        assertEquals(30_000L, PlaybackGuardLogic.clampedSkipMs(30))
        assertEquals(3_600_000L, PlaybackGuardLogic.clampedSkipMs(3_600))
    }

    @Test
    fun clampedSkipMsRejectsCorruptedSeconds() {
        assertEquals(1_000L, PlaybackGuardLogic.clampedSkipMs(0))
        assertEquals(1_000L, PlaybackGuardLogic.clampedSkipMs(-10))
        assertEquals(3_600_000L, PlaybackGuardLogic.clampedSkipMs(86_400))
        assertEquals(3_600_000L, PlaybackGuardLogic.clampedSkipMs(Int.MAX_VALUE))
    }

    @Test
    fun clampedSkipMsFromMsBoundsMilliseconds() {
        assertEquals(10_000L, PlaybackGuardLogic.clampedSkipMsFromMs(10_000L))
        assertEquals(1_000L, PlaybackGuardLogic.clampedSkipMsFromMs(0L))
        assertEquals(1_000L, PlaybackGuardLogic.clampedSkipMsFromMs(-5_000L))
        assertEquals(3_600_000L, PlaybackGuardLogic.clampedSkipMsFromMs(Long.MAX_VALUE))
    }

    @Test
    fun clampedSeekTargetMsBoundsToKnownDuration() {
        assertEquals(0L, PlaybackGuardLogic.clampedSeekTargetMs(-5_000L, 60_000L))
        assertEquals(30_000L, PlaybackGuardLogic.clampedSeekTargetMs(30_000L, 60_000L))
        assertEquals(60_000L, PlaybackGuardLogic.clampedSeekTargetMs(90_000L, 60_000L))
    }

    @Test
    fun clampedSeekTargetMsOnlyBoundsBelowWhenDurationUnknown() {
        assertEquals(0L, PlaybackGuardLogic.clampedSeekTargetMs(-1L, 0L))
        assertEquals(90_000L, PlaybackGuardLogic.clampedSeekTargetMs(90_000L, 0L))
        assertEquals(90_000L, PlaybackGuardLogic.clampedSeekTargetMs(90_000L, -1L))
    }

    @Test
    fun errorSkipBudgetSpendsOneUnitPerAdvance() {
        val budget = PlaybackGuardLogic.ErrorSkipBudget(maxSkips = 3)
        assertFalse(budget.hasReachedLimit)
        assertTrue(budget.tryConsume())
        assertTrue(budget.tryConsume())
        assertEquals(2, budget.consecutiveSkips)
        assertTrue(budget.tryConsume())
        assertTrue(budget.hasReachedLimit)
        assertFalse(budget.tryConsume())
        assertEquals(3, budget.consecutiveSkips)
    }

    @Test
    fun errorSkipBudgetResetRefills() {
        val budget = PlaybackGuardLogic.ErrorSkipBudget(maxSkips = 1)
        assertTrue(budget.tryConsume())
        assertFalse(budget.tryConsume())
        budget.reset()
        assertEquals(0, budget.consecutiveSkips)
        assertTrue(budget.tryConsume())
    }

    @Test
    fun errorSkipResetNeedsSustainedPlayback() {
        assertFalse(PlaybackGuardLogic.shouldResetErrorSkips(0L))
        assertFalse(
            PlaybackGuardLogic.shouldResetErrorSkips(
                PlaybackGuardLogic.SUSTAINED_PLAYBACK_RESET_MS - 1L,
            ),
        )
        assertTrue(
            PlaybackGuardLogic.shouldResetErrorSkips(
                PlaybackGuardLogic.SUSTAINED_PLAYBACK_RESET_MS,
            ),
        )
    }
}
