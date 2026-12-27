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

    @Test
    fun localeNormalization() {
        assertEquals("en", Strings.normalizeLocale("en-US"))
        assertEquals("en", Strings.normalizeLocale("EN_gb"))
        assertEquals("zh-CN", Strings.normalizeLocale("zh-cn"))
        assertEquals("zh-CN", Strings.normalizeLocale("zh-Hans"))
        assertEquals("zh-CN", Strings.normalizeLocale("zh-Hans-CN"))
        assertEquals("zh-TW", Strings.normalizeLocale("zh-Hant"))
        assertEquals("zh-TW", Strings.normalizeLocale("zh-TW"))
        // End to end: variant tags pick the right table.
        assertEquals(Strings.t("en", "settings"), Strings.t("en-US", "settings"))
        assertEquals(Strings.t("zh-CN", "settings"), Strings.t("zh-Hans", "settings"))
    }

    @Test
    fun allLocalesShareKeysAndFormatSpecifiers() {
        val tables = Strings.localeTables()
        val reference = tables.getValue("zh-TW")
        fun specifiers(value: String): List<String> {
            val out = mutableListOf<String>()
            var i = 0
            while (i < value.length) {
                if (value[i] == '%' && i + 1 < value.length) {
                    out += value.substring(i, i + 2)
                    i += 2
                } else {
                    i++
                }
            }
            return out
        }
        for ((locale, table) in tables) {
            assertEquals(reference.keys, table.keys, locale)
            for (key in reference.keys) {
                assertEquals(
                    specifiers(reference.getValue(key)),
                    specifiers(table.getValue(key)),
                    "$locale/$key",
                )
            }
        }
    }
}
