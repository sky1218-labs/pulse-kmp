package dev.pulse.kmp.ui

/** Minimal dependency-free Markdown subset for release notes (docs/DECISIONS.md (y)). Unrecognized input stays literal. */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val inlines: List<MarkdownInline>) : MarkdownBlock
    data class Paragraph(val inlines: List<MarkdownInline>) : MarkdownBlock
    data class BulletList(val items: List<List<MarkdownInline>>) : MarkdownBlock
    data class OrderedList(val items: List<List<MarkdownInline>>) : MarkdownBlock
    data class CodeBlock(val code: String) : MarkdownBlock
    data class Quote(val inlines: List<MarkdownInline>) : MarkdownBlock
    data object Rule : MarkdownBlock
}

sealed interface MarkdownInline {
    data class Text(val text: String) : MarkdownInline
    data class Bold(val inlines: List<MarkdownInline>) : MarkdownInline
    data class Italic(val inlines: List<MarkdownInline>) : MarkdownInline
    data class Strike(val inlines: List<MarkdownInline>) : MarkdownInline
    data class Code(val text: String) : MarkdownInline
    data class Link(val inlines: List<MarkdownInline>, val url: String) : MarkdownInline
}

object Markdown {

    private const val MAX_HEADING_LEVEL = 6
    private const val MAX_ORDERED_ITEM_DIGITS = 9

    fun parse(text: String): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> i++

                trimmed.startsWith("```") -> {
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        code.append(lines[i]).append("\n")
                        i++
                    }
                    i++
                    blocks += MarkdownBlock.CodeBlock(code.toString().trimEnd('\n'))
                }

                isRule(trimmed) -> {
                    blocks += MarkdownBlock.Rule
                    i++
                }

                headingLevel(trimmed) > 0 -> {
                    val level = headingLevel(trimmed)
                    // Closing hashes only count when space-separated ("## Title ##");
                    // "## C#" keeps its trailing hash.
                    val content = trimmed.drop(level).trim()
                        .replace(Regex("\\s+#+\\s*$"), "").trim()
                    blocks += MarkdownBlock.Heading(level, parseInlines(content))
                    i++
                }

                trimmed.startsWith(">") -> {
                    val quote = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        if (quote.isNotEmpty()) quote.append(" ")
                        quote.append(lines[i].trim().removePrefix(">").trim())
                        i++
                    }
                    blocks += MarkdownBlock.Quote(parseInlines(quote.toString()))
                }

                bulletItem(trimmed) != null -> {
                    val items = mutableListOf<List<MarkdownInline>>()
                    while (i < lines.size) {
                        val item = bulletItem(lines[i].trim()) ?: break
                        items += parseInlines(item)
                        i++
                    }
                    blocks += MarkdownBlock.BulletList(items)
                }

                orderedItem(trimmed) != null -> {
                    val items = mutableListOf<List<MarkdownInline>>()
                    while (i < lines.size) {
                        val item = orderedItem(lines[i].trim()) ?: break
                        items += parseInlines(item)
                        i++
                    }
                    blocks += MarkdownBlock.OrderedList(items)
                }

                else -> {
                    val paragraph = StringBuilder()
                    while (i < lines.size) {
                        val paragraphLine = lines[i].trim()
                        if (paragraphLine.isEmpty() || startsBlock(paragraphLine)) break
                        if (paragraph.isNotEmpty()) paragraph.append(" ")
                        paragraph.append(paragraphLine)
                        i++
                    }
                    if (paragraph.isNotEmpty()) {
                        blocks += MarkdownBlock.Paragraph(parseInlines(paragraph.toString()))
                    }
                }
            }
        }
        return blocks
    }

    private fun startsBlock(trimmed: String): Boolean =
        trimmed.startsWith("```") || isRule(trimmed) || headingLevel(trimmed) > 0 ||
            trimmed.startsWith(">") || bulletItem(trimmed) != null || orderedItem(trimmed) != null

    private fun isRule(trimmed: String): Boolean {
        val nonSpaceChars = trimmed.filter { it != ' ' }
        return nonSpaceChars.length >= 3 &&
            nonSpaceChars[0] in "-*_" &&
            nonSpaceChars.all { it == nonSpaceChars[0] }
    }

    private fun headingLevel(trimmed: String): Int {
        var hashCount = 0
        while (hashCount < trimmed.length && trimmed[hashCount] == '#') hashCount++
        return if (hashCount in 1..MAX_HEADING_LEVEL &&
            hashCount < trimmed.length && trimmed[hashCount] == ' '
        ) hashCount else 0
    }

    private fun bulletItem(trimmed: String): String? {
        if (trimmed.length >= 2 && (trimmed[0] == '-' || trimmed[0] == '*' || trimmed[0] == '+') &&
            trimmed[1] == ' '
        ) {
            return trimmed.substring(2).trim()
        }
        return null
    }

    private fun orderedItem(trimmed: String): String? {
        var digitCount = 0
        while (digitCount < trimmed.length && trimmed[digitCount].isDigit()) digitCount++
        if (digitCount in 1..MAX_ORDERED_ITEM_DIGITS && digitCount + 1 < trimmed.length &&
            (trimmed[digitCount] == '.' || trimmed[digitCount] == ')') &&
            trimmed[digitCount + 1] == ' '
        ) {
            return trimmed.substring(digitCount + 2).trim()
        }
        return null
    }

    /** Inline parsing; unmatched markers stay literal. */
    private fun parseInlines(text: String): List<MarkdownInline> {
        val inlines = mutableListOf<MarkdownInline>()
        val textBuffer = StringBuilder()
        fun flushTextBuffer() {
            if (textBuffer.isNotEmpty()) {
                inlines += MarkdownInline.Text(textBuffer.toString())
                textBuffer.clear()
            }
        }
        var i = 0
        while (i < text.length) {
            val remaining = text.substring(i)
            when {
                remaining.startsWith("**") ||
                    (remaining.startsWith("__") && !isIntrawordUnderscore(text, i)) -> {
                    val marker = remaining.substring(0, 2)
                    val end = findClosingMarker(text, marker, i + 2)
                    if (end > i + 2) {
                        flushTextBuffer()
                        inlines += MarkdownInline.Bold(parseInlines(text.substring(i + 2, end)))
                        i = end + 2
                    } else {
                        textBuffer.append(marker)
                        i += 2
                    }
                }

                remaining.startsWith("~~") -> {
                    val end = text.indexOf("~~", i + 2)
                    if (end > i + 2) {
                        flushTextBuffer()
                        inlines += MarkdownInline.Strike(parseInlines(text.substring(i + 2, end)))
                        i = end + 2
                    } else {
                        textBuffer.append("~~")
                        i += 2
                    }
                }

                remaining.startsWith("`") -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flushTextBuffer()
                        inlines += MarkdownInline.Code(text.substring(i + 1, end))
                        i = end + 1
                    } else {
                        textBuffer.append('`')
                        i++
                    }
                }

                remaining.startsWith("![") || remaining.startsWith("[") -> {
                    val labelStart = if (remaining.startsWith("![")) i + 2 else i + 1
                    val labelEnd = text.indexOf("](", labelStart)
                    // Balanced parens: URLs may contain "(...)", so the first
                    // ')' is not always the end; an optional "title" is dropped.
                    var urlEnd = -1
                    if (labelEnd >= 0) {
                        var parenDepth = 0
                        var scanIndex = labelEnd + 2
                        while (scanIndex < text.length) {
                            when (text[scanIndex]) {
                                '(' -> parenDepth++
                                ')' -> if (parenDepth == 0) {
                                    urlEnd = scanIndex
                                    break
                                } else {
                                    parenDepth--
                                }
                            }
                            scanIndex++
                        }
                    }
                    if (labelEnd >= 0 && urlEnd > labelEnd + 2) {
                        flushTextBuffer()
                        val label = text.substring(labelStart, labelEnd)
                        val rawUrl = text.substring(labelEnd + 2, urlEnd).trim()
                        val url = rawUrl.substringBefore(' ').substringBefore('\t')
                            .removeSurrounding("<", ">")
                        inlines += MarkdownInline.Link(parseInlines(label), url)
                        i = urlEnd + 1
                    } else {
                        textBuffer.append(text[i])
                        i++
                    }
                }

                remaining.startsWith("*") ||
                    (remaining.startsWith("_") && !isIntrawordUnderscore(text, i)) -> {
                    val marker = text[i]
                    val end = findClosingMarker(text, marker.toString(), i + 1)
                    if (end > i + 1) {
                        flushTextBuffer()
                        inlines += MarkdownInline.Italic(parseInlines(text.substring(i + 1, end)))
                        i = end + 1
                    } else {
                        textBuffer.append(marker)
                        i++
                    }
                }

                else -> {
                    textBuffer.append(text[i])
                    i++
                }
            }
        }
        flushTextBuffer()
        return inlines
    }

    /** Underscore flanked by word characters (snake_case) is literal, not emphasis. */
    private fun isIntrawordUnderscore(text: String, index: Int): Boolean {
        val before = text.getOrNull(index - 1)
        val after = text.getOrNull(index + 1)
        return before != null && (before.isLetterOrDigit() || before == '_') &&
            after != null && (after.isLetterOrDigit() || after == '_')
    }

    private fun findClosingMarker(text: String, marker: String, from: Int): Int {
        var candidateIndex = text.indexOf(marker, from)
        while (candidateIndex >= 0 && marker.startsWith("_") &&
            isIntrawordUnderscore(text, candidateIndex)
        ) {
            candidateIndex = text.indexOf(marker, candidateIndex + 1)
        }
        return candidateIndex
    }
}
