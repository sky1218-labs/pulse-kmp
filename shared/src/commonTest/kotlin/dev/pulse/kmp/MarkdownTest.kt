package dev.pulse.kmp

import dev.pulse.kmp.ui.Markdown
import dev.pulse.kmp.ui.MarkdownBlock
import dev.pulse.kmp.ui.MarkdownInline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownTest {

    private fun plainTextOf(inlines: List<MarkdownInline>): String = inlines.joinToString("") {
        when (it) {
            is MarkdownInline.Text -> it.text
            is MarkdownInline.Bold -> plainTextOf(it.inlines)
            is MarkdownInline.Italic -> plainTextOf(it.inlines)
            is MarkdownInline.Strike -> plainTextOf(it.inlines)
            is MarkdownInline.Code -> it.text
            is MarkdownInline.Link -> plainTextOf(it.inlines)
        }
    }

    @Test
    fun headingsParagraphsAndListsParse() {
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
        val heading = blocks[0] as MarkdownBlock.Heading
        assertEquals(2, heading.level)
        assertEquals("What's new", plainTextOf(heading.inlines))
        val paragraph = blocks[1] as MarkdownBlock.Paragraph
        assertEquals("Some bold text and a link.", plainTextOf(paragraph.inlines))
        assertTrue(paragraph.inlines.any { it is MarkdownInline.Bold })
        val link = paragraph.inlines.filterIsInstance<MarkdownInline.Link>().single()
        assertEquals("https://example.com", link.url)
        val bullets = blocks[2] as MarkdownBlock.BulletList
        assertEquals(listOf("first", "second code"), bullets.items.map { plainTextOf(it) })
        val ordered = blocks[3] as MarkdownBlock.OrderedList
        assertEquals(listOf("one", "two"), ordered.items.map { plainTextOf(it) })
    }

    @Test
    fun codeBlockQuoteRuleAndItalicParse() {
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
        assertEquals("raw **not bold**", (blocks[0] as MarkdownBlock.CodeBlock).code)
        val quote = blocks[1] as MarkdownBlock.Quote
        assertEquals("quoted words", plainTextOf(quote.inlines))
        assertTrue(quote.inlines.any { it is MarkdownInline.Italic })
        assertEquals(MarkdownBlock.Rule, blocks[2])
    }

    @Test
    fun unmatchedMarkersStayLiteralAndNothingIsLost() {
        val blocks = Markdown.parse("a **unclosed and *also unclosed")
        assertEquals(1, blocks.size)
        assertEquals("a **unclosed and *also unclosed", plainTextOf((blocks[0] as MarkdownBlock.Paragraph).inlines))
    }

    @Test
    fun changelogStyleReleaseNotesParseFully() {
        val markdown = """
            ## Pulse 1.0.8 — haptics (2026-12-04)

            - **Haptic feedback everywhere**: taps, toggles, sliders.
            - **Sort direction**: ascending/descending in every sort dialog.

            ### Download
            - `pulse-android-arm64-v8a.apk` — most modern phones

            See [CHANGELOG.md](https://example.com/CHANGELOG.md) for details.
        """.trimIndent()
        val blocks = Markdown.parse(markdown)
        assertEquals(5, blocks.size)
        assertEquals(2, (blocks[0] as MarkdownBlock.Heading).level)
        assertEquals(2, (blocks[1] as MarkdownBlock.BulletList).items.size)
        assertEquals(3, (blocks[2] as MarkdownBlock.Heading).level)
        assertEquals(1, (blocks[3] as MarkdownBlock.BulletList).items.size)
        val last = blocks[4] as MarkdownBlock.Paragraph
        assertEquals("See CHANGELOG.md for details.", plainTextOf(last.inlines))
    }

    @Test
    fun emptyInputParsesToNoBlocks() {
        assertEquals(emptyList(), Markdown.parse(""))
        assertEquals(emptyList(), Markdown.parse("\n\n  \n"))
    }

    @Test
    fun headingTrailingHashOnlyWhenSpaceSeparated() {
        val hashTitle = Markdown.parse("## C#").single() as MarkdownBlock.Heading
        assertEquals("C#", plainTextOf(hashTitle.inlines))
        val closedHeading = Markdown.parse("## Title ##").single() as MarkdownBlock.Heading
        assertEquals("Title", plainTextOf(closedHeading.inlines))
    }

    @Test
    fun linkUrlKeepsBalancedParensAndDropsTitle() {
        val paragraph = Markdown.parse(
            "see [wiki](https://en.wikipedia.org/wiki/A_(b)) and " +
                "[titled](https://example.com/x \"the title\") end",
        ).single() as MarkdownBlock.Paragraph
        val links = paragraph.inlines.filterIsInstance<MarkdownInline.Link>()
        assertEquals(2, links.size)
        assertEquals("https://en.wikipedia.org/wiki/A_(b)", links[0].url)
        assertEquals("https://example.com/x", links[1].url)
        assertEquals("see wiki and titled end", plainTextOf(paragraph.inlines))
    }

    @Test
    fun intrawordUnderscoreStaysLiteral() {
        val paragraph = Markdown.parse("the snake_case_name and _real italic_ here")
            .single() as MarkdownBlock.Paragraph
        assertEquals("the snake_case_name and real italic here", plainTextOf(paragraph.inlines))
        val italics = paragraph.inlines.filterIsInstance<MarkdownInline.Italic>()
        assertEquals(1, italics.size)
        assertEquals("real italic", plainTextOf(italics[0].inlines))
    }
}
