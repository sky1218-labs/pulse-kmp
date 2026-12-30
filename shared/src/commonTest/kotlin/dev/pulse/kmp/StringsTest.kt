package dev.pulse.kmp

import dev.pulse.kmp.ui.Strings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StringsTest {

    @Test
    fun escapedPercentRendersOnce() {
        for (locale in listOf("zh-TW", "en", "zh-CN")) {
            val text = Strings.translate(locale, "updateDownloading", 42)
            assertFalse(text.contains("%%"), "$locale: $text")
            assertTrue(text.contains("42%"), "$locale: $text")
        }
    }

    @Test
    fun stringArgumentIsSubstituted() {
        assertTrue(Strings.translate("en", "updateHint", "v9").contains("v9"))
    }

    @Test
    fun missingKeyFallsBackToKey() {
        assertEquals("noSuchKey", Strings.translate("en", "noSuchKey"))
    }

    @Test
    fun localeTagsNormalizeToSupportedLocales() {
        assertEquals("en", Strings.normalizeLocale("en-US"))
        assertEquals("en", Strings.normalizeLocale("EN_gb"))
        assertEquals("zh-CN", Strings.normalizeLocale("zh-cn"))
        assertEquals("zh-CN", Strings.normalizeLocale("zh-Hans"))
        assertEquals("zh-CN", Strings.normalizeLocale("zh-Hans-CN"))
        assertEquals("zh-TW", Strings.normalizeLocale("zh-Hant"))
        assertEquals("zh-TW", Strings.normalizeLocale("zh-TW"))
        assertEquals(Strings.translate("en", "settings"), Strings.translate("en-US", "settings"))
        assertEquals(Strings.translate("zh-CN", "settings"), Strings.translate("zh-Hans", "settings"))
    }

    @Test
    fun allLocalesShareKeysAndFormatSpecifiers() {
        val tables = Strings.localeTables()
        val reference = tables.getValue("zh-TW")
        fun formatSpecifiers(value: String): List<String> {
            val found = mutableListOf<String>()
            var index = 0
            while (index < value.length) {
                if (value[index] == '%' && index + 1 < value.length) {
                    found += value.substring(index, index + 2)
                    index += 2
                } else {
                    index++
                }
            }
            return found
        }
        for ((locale, table) in tables) {
            assertEquals(reference.keys, table.keys, locale)
            for (key in reference.keys) {
                assertEquals(
                    formatSpecifiers(reference.getValue(key)),
                    formatSpecifiers(table.getValue(key)),
                    "$locale/$key",
                )
            }
        }
    }
}
