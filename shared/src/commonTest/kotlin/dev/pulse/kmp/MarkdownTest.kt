package dev.pulse.kmp

import dev.pulse.kmp.ui.Markdown
import dev.pulse.kmp.ui.MdBlock
import dev.pulse.kmp.ui.MdInline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownTest {

    private fun textOf(inlines: List<MdInline>): String = inlines.joinToString("") {
        when (it) {
            is MdInline.Text -> it.text
            is MdInline.Bold -> textOf(it.inlines)
            is MdInline.Italic -> textOf(it.inlines)
            is MdInline.Strike -> textOf(it.inlines)
            is MdInline.Code -> it.text
            is MdInline.Link -> textOf(it.inlines)
        }
    }

    @Test
    fun headingsParagraphsAndLists() {
        val blocks = Markdown.parse(
            """
            ## What's new

            Some **bold** text and a [link](https://example.com).

            - first
            - second `code`

            1. one
            2. two
            """.trimIndent(),
        )
        assertEquals(4, blocks.size)
        val heading = blocks[0] as MdBlock.Heading
        assertEquals(2, heading.level)
        assertEquals("What's new", textOf(heading.inlines))
        val para = blocks[1] as MdBlock.Paragraph
        assertEquals("Some bold text and a link.", textOf(para.inlines))
        assertTrue(para.inlines.any { it is MdInline.Bold })
        val link = para.inlines.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://example.com", link.url)
        val bullets = blocks[2] as MdBlock.BulletList
        assertEquals(listOf("first", "second code"), bullets.items.map { textOf(it) })
        val ordered = blocks[3] as MdBlock.OrderedList
        assertEquals(listOf("one", "two"), ordered.items.map { textOf(it) })
    }

    @Test
    fun codeBlockQuoteRuleAndItalic() {
        val blocks = Markdown.parse(
            """
            ```text
            raw **not bold**
            ```

            > quoted *words*

            ---
            """.trimIndent(),
        )
        assertEquals(3, blocks.size)
        assertEquals("raw **not bold**", (blocks[0] as MdBlock.CodeBlock).code)
        val quote = blocks[1] as MdBlock.Quote
        assertEquals("quoted words", textOf(quote.inlines))
        assertTrue(quote.inlines.any { it is MdInline.Italic })
        assertEquals(MdBlock.Rule, blocks[2])
    }

    @Test
    fun unmatchedMarkersStayLiteralAndNothingIsLost() {
        val blocks = Markdown.parse("a **unclosed and *also unclosed")
        assertEquals(1, blocks.size)
        assertEquals("a **unclosed and *also unclosed", textOf((blocks[0] as MdBlock.Paragraph).inlines))
    }

    @Test
    fun changelogStyleReleaseNotesParseFully() {
        val md = """
            ## Pulse 1.0.8 — haptics (2026-12-04)

            - **Haptic feedback everywhere**: taps, toggles, sliders.
            - **Sort direction**: ascending/descending in every sort dialog.

            ### Download
            - `pulse-android-arm64-v8a.apk` — most modern phones

            See [CHANGELOG.md](https://example.com/CHANGELOG.md) for details.
        """.trimIndent()
        val blocks = Markdown.parse(md)
        assertEquals(5, blocks.size)
        assertEquals(2, (blocks[0] as MdBlock.Heading).level)
        assertEquals(2, (blocks[1] as MdBlock.BulletList).items.size)
        assertEquals(3, (blocks[2] as MdBlock.Heading).level)
        assertEquals(1, (blocks[3] as MdBlock.BulletList).items.size)
        val last = blocks[4] as MdBlock.Paragraph
        assertEquals("See CHANGELOG.md for details.", textOf(last.inlines))
    }

    @Test
    fun emptyInputParsesToNoBlocks() {
        assertEquals(emptyList(), Markdown.parse(""))
        assertEquals(emptyList(), Markdown.parse("\n\n  \n"))
    }
}
