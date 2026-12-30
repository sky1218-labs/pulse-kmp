package dev.pulse.kmp

import dev.pulse.kmp.data.SleepRemaining
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SleepRemainingTest {

    private val nowMs = 1_700_000_000_000L

    @Test
    fun remainingIsDeadlineMinusNow() {
        assertEquals(900_000L, SleepRemaining.remainingMs(nowMs + 900_000L, nowMs))
        assertEquals(1L, SleepRemaining.remainingMs(nowMs + 1L, nowMs))
    }

    @Test
    fun unsetDeadlineHasNoRemaining() {
        assertEquals(0L, SleepRemaining.remainingMs(0L, nowMs))
        assertEquals(0L, SleepRemaining.remainingMs(-5L, nowMs))
        assertFalse(SleepRemaining.isActive(0L, nowMs))
        assertNull(SleepRemaining.format(0L, nowMs))
    }

    @Test
    fun expiredDeadlineHasNoRemaining() {
        assertEquals(0L, SleepRemaining.remainingMs(nowMs, nowMs))
        assertEquals(0L, SleepRemaining.remainingMs(nowMs - 60_000L, nowMs))
        assertFalse(SleepRemaining.isActive(nowMs, nowMs))
        assertNull(SleepRemaining.format(nowMs - 1L, nowMs))
    }

    @Test
    fun isActiveWhileDeadlineInFuture() {
        assertTrue(SleepRemaining.isActive(nowMs + 1L, nowMs))
        assertTrue(SleepRemaining.isActive(nowMs + 7_200_000L, nowMs))
    }

    @Test
    fun formatUsesMinutesAndSecondsUnderOneHour() {
        assertEquals("15:00", SleepRemaining.format(nowMs + 900_000L, nowMs))
        assertEquals("14:59", SleepRemaining.format(nowMs + 899_000L, nowMs))
        assertEquals("05:00", SleepRemaining.format(nowMs + 300_000L, nowMs))
        assertEquals("00:01", SleepRemaining.format(nowMs + 1_000L, nowMs))
    }

    @Test
    fun formatUsesHoursMinutesAndSecondsAtOneHourOrMore() {
        assertEquals("01:00:00", SleepRemaining.format(nowMs + 3_600_000L, nowMs))
        assertEquals("02:00:00", SleepRemaining.format(nowMs + 7_200_000L, nowMs))
        assertEquals("01:30:15", SleepRemaining.format(nowMs + 5_415_000L, nowMs))
    }

    @Test
    fun countdownDecreasesWithTime() {
        val deadline = nowMs + 900_000L
        val early = SleepRemaining.remainingMs(deadline, nowMs)
        val later = SleepRemaining.remainingMs(deadline, nowMs + 3_000L)
        assertEquals(3_000L, early - later)
        assertEquals("14:57", SleepRemaining.format(deadline, nowMs + 3_000L))
    }
}
