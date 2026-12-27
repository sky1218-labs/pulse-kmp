package dev.pulse.kmp

import dev.pulse.kmp.ui.Strings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class StringsTest {

    @Test
    fun escapedPercentRendersOnce() {
        for (locale in listOf("zh-TW", "en", "zh-CN")) {
            val text = Strings.t(locale, "updateDownloading", 42)
            assertFalse(text.contains("%%"), "$locale: $text")
            assertEquals(true, text.contains("42%"), "$locale: $text")
        }
    }

    @Test
    fun stringArgSubstituted() {
        assertEquals(true, Strings.t("en", "updateHint", "v9").contains("v9"))
    }

    @Test
    fun missingKeyFallsBackToKey() {
        assertEquals("noSuchKey", Strings.t("en", "noSuchKey"))
    }
}
