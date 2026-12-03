package dev.pulse.kmp

import dev.pulse.kmp.data.SleepRemaining
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sleep-timer countdown display math (v1.0.7): the remaining label
 * must tick from the stored deadline and vanish at expiry; unset
 * (0) means no countdown at all.
 */
class SleepRemainingTest {

    private val now = 1_700_000_000_000L

    @Test
    fun remainingIsDeadlineMinusNow() {
        assertEquals(900_000L, SleepRemaining.remainingMs(now + 900_000L, now))
        assertEquals(1L, SleepRemaining.remainingMs(now + 1L, now))
    }

    @Test
    fun unsetDeadlineHasNoRemaining() {
        assertEquals(0L, SleepRemaining.remainingMs(0L, now))
        assertEquals(0L, SleepRemaining.remainingMs(-5L, now))
        assertFalse(SleepRemaining.isActive(0L, now))
        assertNull(SleepRemaining.format(0L, now))
    }

    @Test
    fun expiredDeadlineHasNoRemaining() {
        assertEquals(0L, SleepRemaining.remainingMs(now, now))
        assertEquals(0L, SleepRemaining.remainingMs(now - 60_000L, now))
        assertFalse(SleepRemaining.isActive(now, now))
        assertNull(SleepRemaining.format(now - 1L, now))
    }

    @Test
    fun activeWhileInFuture() {
        assertTrue(SleepRemaining.isActive(now + 1L, now))
        assertTrue(SleepRemaining.isActive(now + 7_200_000L, now))
    }

    @Test
    fun formatMinutesSeconds() {
        assertEquals("15:00", SleepRemaining.format(now + 900_000L, now))
        assertEquals("14:59", SleepRemaining.format(now + 899_000L, now))
        assertEquals("05:00", SleepRemaining.format(now + 300_000L, now))
        assertEquals("00:01", SleepRemaining.format(now + 1_000L, now))
    }

    @Test
    fun formatHoursMinutesSeconds() {
        assertEquals("01:00:00", SleepRemaining.format(now + 3_600_000L, now))
        assertEquals("02:00:00", SleepRemaining.format(now + 7_200_000L, now))
        assertEquals("01:30:15", SleepRemaining.format(now + 5_415_000L, now))
    }

    @Test
    fun countdownDecreasesWithTime() {
        val deadline = now + 900_000L
        val early = SleepRemaining.remainingMs(deadline, now)
        val later = SleepRemaining.remainingMs(deadline, now + 3_000L)
        assertEquals(3_000L, early - later)
        assertEquals("14:57", SleepRemaining.format(deadline, now + 3_000L))
    }
}
