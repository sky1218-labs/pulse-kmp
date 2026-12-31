package dev.pulse.kmp.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the deterministic fixture set the agent backdoor seeds into
 * MediaStore: names, durations and WAV bytes must never drift, or CI
 * assertions against seeded tracks break silently. */
class FixtureSeederTest {

    @Test
    fun fixtureListCoversRequiredCases() {
        val fixtures = FixtureSeeder.fixtures
        val titles = fixtures.map { it.title }
        for (index in 1..5) {
            assertTrue("missing pulse-agent-0$index", "pulse-agent-0$index" in titles)
        }
        assertTrue(fixtures.any { it.fileName == "pulse-agent-broken.mp3" && it.isBroken })
        assertTrue(fixtures.any { it.durationSeconds == 2 && !it.isBroken })
        assertTrue(fixtures.any { fixture -> fixture.fileName.any { it.code > 127 } })
        assertEquals(fixtures.size, fixtures.map { it.fileName }.distinct().size)
        assertEquals(fixtures.size, fixtures.map { it.title }.distinct().size)
    }

    @Test
    fun numberedFixturesHaveDistinctDurationsAndFrequencies() {
        val numbered = FixtureSeeder.fixtures.filter { it.title.matches(Regex("pulse-agent-0[1-5]")) }
        assertEquals(5, numbered.size)
        assertEquals(5, numbered.map { it.durationSeconds }.distinct().size)
        assertEquals(5, numbered.map { it.frequencyHz }.distinct().size)
        assertTrue(numbered.all { it.durationSeconds in 5..65 })
        assertTrue(numbered.all { it.mimeType == "audio/x-wav" && it.fileName.endsWith(".wav") })
    }

    @Test
    fun wavBytesHaveCanonicalHeaderAndDurationSizedData() {
        val durationSeconds = 3
        val bytes = FixtureSeeder.wavBytes(durationSeconds = durationSeconds, frequencyHz = 440)
        val expectedDataBytes = FixtureSeeder.SAMPLE_RATE_HZ * durationSeconds * 2
        assertEquals(44 + expectedDataBytes, bytes.size)
        assertEquals("RIFF", bytes.decodeToString(0, 4))
        assertEquals("WAVE", bytes.decodeToString(8, 12))
        assertEquals("fmt ", bytes.decodeToString(12, 16))
        assertEquals("data", bytes.decodeToString(36, 40))
        assertEquals(36 + expectedDataBytes, readLittleEndianInt(bytes, 4))
        assertEquals(1, readLittleEndianShort(bytes, 20).toInt()) // PCM
        assertEquals(1, readLittleEndianShort(bytes, 22).toInt()) // mono
        assertEquals(FixtureSeeder.SAMPLE_RATE_HZ, readLittleEndianInt(bytes, 24))
        assertEquals(FixtureSeeder.SAMPLE_RATE_HZ * 2, readLittleEndianInt(bytes, 28)) // byte rate
        assertEquals(2, readLittleEndianShort(bytes, 32).toInt()) // block align
        assertEquals(16, readLittleEndianShort(bytes, 34).toInt()) // bits per sample
        assertEquals(expectedDataBytes, readLittleEndianInt(bytes, 40))
    }

    @Test
    fun wavBytesAreDeterministicAndNotSilent() {
        val first = FixtureSeeder.wavBytes(durationSeconds = 2, frequencyHz = 330)
        val second = FixtureSeeder.wavBytes(durationSeconds = 2, frequencyHz = 330)
        assertTrue(first.contentEquals(second))
        val peak = (44 until first.size step 2).maxOf { offset ->
            kotlin.math.abs(readLittleEndianShort(first, offset).toInt())
        }
        assertTrue("sine fixture must be audible, peak=$peak", peak > 1000)
    }

    @Test
    fun brokenFixtureBytesAreNotPlayableAudio() {
        val bytes = FixtureSeeder.brokenBytes()
        assertTrue(bytes.size > 1024)
        assertTrue(!bytes.decodeToString(0, 3).startsWith("ID3"))
        assertTrue(bytes.contentEquals(FixtureSeeder.brokenBytes()))
    }

    @Test
    fun fixtureBytesMatchSpec() {
        for (fixture in FixtureSeeder.fixtures) {
            val bytes = FixtureSeeder.bytesFor(fixture)
            if (fixture.isBroken) {
                assertTrue(bytes.contentEquals(FixtureSeeder.brokenBytes()))
            } else {
                val expected = 44 + FixtureSeeder.SAMPLE_RATE_HZ * fixture.durationSeconds * 2
                assertEquals(fixture.fileName, expected, bytes.size)
            }
        }
    }

    private fun readLittleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readLittleEndianShort(bytes: ByteArray, offset: Int): Short =
        ((bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)).toShort()
}
