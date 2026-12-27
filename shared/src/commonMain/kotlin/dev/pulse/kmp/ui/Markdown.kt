package dev.pulse.kmp.ui

/** Minimal dependency-free Markdown subset for release notes (docs/DECISIONS.md (y)). Unrecognised input stays literal. */
sealed interface MdBlock {
    data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock
    data class Paragraph(val inlines: List<MdInline>) : MdBlock
    data class BulletList(val items: List<List<MdInline>>) : MdBlock
    data class OrderedList(val items: List<List<MdInline>>) : MdBlock
    data class CodeBlock(val code: String) : MdBlock
    data class Quote(val inlines: List<MdInline>) : MdBlock
    data object Rule : MdBlock
}

sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Bold(val inlines: List<MdInline>) : MdInline
    data class Italic(val inlines: List<MdInline>) : MdInline
    data class Strike(val inlines: List<MdInline>) : MdInline
    data class Code(val text: String) : MdInline
    data class Link(val inlines: List<MdInline>, val url: String) : MdInline
}

object Markdown {

    fun parse(text: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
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
                    i++ // closing fence (or EOF)
                    blocks += MdBlock.CodeBlock(code.toString().trimEnd('\n'))
                }

                isRule(trimmed) -> {
                    blocks += MdBlock.Rule
                    i++
                }

                headingLevel(trimmed) > 0 -> {
                    val level = headingLevel(trimmed)
                    // Closing hashes only count when space-separated ("## Title ##");
                    // "## C#" keeps its trailing hash.
                    val content = trimmed.drop(level).trim()
                        .replace(Regex("\\s+#+\\s*$"), "").trim()
                    blocks += MdBlock.Heading(level, parseInlines(content))
                    i++
                }

                trimmed.startsWith(">") -> {
                    val quote = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        if (quote.isNotEmpty()) quote.append(" ")
                        quote.append(lines[i].trim().removePrefix(">").trim())
                        i++
                    }
                    blocks += MdBlock.Quote(parseInlines(quote.toString()))
                }

                bulletItem(trimmed) != null -> {
                    val items = mutableListOf<List<MdInline>>()
                    while (i < lines.size) {
                        val item = bulletItem(lines[i].trim()) ?: break
                        items += parseInlines(item)
                        i++
                    }
                    blocks += MdBlock.BulletList(items)
                }

                orderedItem(trimmed) != null -> {
                    val items = mutableListOf<List<MdInline>>()
                    while (i < lines.size) {
                        val item = orderedItem(lines[i].trim()) ?: break
                        items += parseInlines(item)
                        i++
                    }
                    blocks += MdBlock.OrderedList(items)
                }

                else -> {
                    val para = StringBuilder()
                    while (i < lines.size) {
                        val l = lines[i].trim()
                        if (l.isEmpty() || startsBlock(l)) break
                        if (para.isNotEmpty()) para.append(" ")
                        para.append(l)
                        i++
                    }
                    if (para.isNotEmpty()) blocks += MdBlock.Paragraph(parseInlines(para.toString()))
                }
            }
        }
        return blocks
    }

    private fun startsBlock(trimmed: String): Boolean =
        trimmed.startsWith("```") || isRule(trimmed) || headingLevel(trimmed) > 0 ||
            trimmed.startsWith(">") || bulletItem(trimmed) != null || orderedItem(trimmed) != null

    private fun isRule(trimmed: String): Boolean {
        if (trimmed.length < 3) return false
        val chars = trimmed.filter { it != ' ' }
        return chars.all { it == '-' } && chars.length >= 3 ||
            chars.all { it == '*' } && chars.length >= 3 ||
            chars.all { it == '_' } && chars.length >= 3
    }

    private fun headingLevel(trimmed: String): Int {
        var n = 0
        while (n < trimmed.length && trimmed[n] == '#') n++
        return if (n in 1..6 && n < trimmed.length && trimmed[n] == ' ') n else 0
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
        var n = 0
        while (n < trimmed.length && trimmed[n].isDigit()) n++
        if (n in 1..9 && n + 1 < trimmed.length &&
            (trimmed[n] == '.' || trimmed[n] == ')') && trimmed[n + 1] == ' '
        ) {
            return trimmed.substring(n + 2).trim()
        }
        return null
    }

    /** Inline parsing; unmatched markers stay literal. */
    fun parseInlines(text: String): List<MdInline> {
        val out = mutableListOf<MdInline>()
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                out += MdInline.Text(buf.toString())
                buf.clear()
            }
        }
        var i = 0
        while (i < text.length) {
            val rest = text.substring(i)
            when {
                rest.startsWith("**") ||
                    (rest.startsWith("__") && !isIntrawordUnderscore(text, i)) -> {
                    val marker = rest.substring(0, 2)
                    val end = findClosingMarker(text, marker, i + 2)
                    if (end > i + 2) {
                        flush()
                        out += MdInline.Bold(parseInlines(text.substring(i + 2, end)))
                        i = end + 2
                    } else {
                        buf.append(marker)
                        i += 2
                    }
                }

                rest.startsWith("~~") -> {
                    val end = text.indexOf("~~", i + 2)
                    if (end > i + 2) {
                        flush()
                        out += MdInline.Strike(parseInlines(text.substring(i + 2, end)))
                        i = end + 2
                    } else {
                        buf.append("~~")
                        i += 2
                    }
                }

                rest.startsWith("`") -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flush()
                        out += MdInline.Code(text.substring(i + 1, end))
                        i = end + 1
                    } else {
                        buf.append('`')
                        i++
                    }
                }

                rest.startsWith("![") || rest.startsWith("[") -> {
                    val labelStart = if (rest.startsWith("![")) i + 2 else i + 1
                    val close = text.indexOf("](", labelStart)
                    // Balanced parens: Wikipedia-style URLs contain "(...)" and
                    // must not truncate at the first ')'. Optional "title" after
                    // whitespace is dropped, not folded into the URL.
                    var urlEnd = -1
                    if (close >= 0) {
                        var depth = 0
                        var j = close + 2
                        while (j < text.length) {
                            when (text[j]) {
                                '(' -> depth++
                                ')' -> if (depth == 0) {
                                    urlEnd = j
                                    break
                                } else {
                                    depth--
                                }
                            }
                            j++
                        }
                    }
                    if (close >= 0 && urlEnd > close + 2) {
                        flush()
                        val label = text.substring(labelStart, close)
                        val rawUrl = text.substring(close + 2, urlEnd).trim()
                        val url = rawUrl.substringBefore(' ').substringBefore('\t')
                            .removeSurrounding("<", ">")
                        out += MdInline.Link(parseInlines(label), url)
                        i = urlEnd + 1
                    } else {
                        buf.append(text[i])
                        i++
                    }
                }

                rest.startsWith("*") ||
                    (rest.startsWith("_") && !isIntrawordUnderscore(text, i)) -> {
                    val marker = text[i]
                    val end = findClosingMarker(text, marker.toString(), i + 1)
                    if (end > i + 1) {
                        flush()
                        out += MdInline.Italic(parseInlines(text.substring(i + 1, end)))
                        i = end + 1
                    } else {
                        buf.append(marker)
                        i++
                    }
                }

                else -> {
                    buf.append(text[i])
                    i++
                }
            }
        }
        flush()
        return out
    }

    /** Underscore flanked by word characters (snake_case) is literal, not emphasis. */
    private fun isIntrawordUnderscore(text: String, index: Int): Boolean {
        val before = text.getOrNull(index - 1)
        val after = text.getOrNull(index + 1)
        return before != null && (before.isLetterOrDigit() || before == '_') &&
            after != null && (after.isLetterOrDigit() || after == '_')
    }

    /** Closing marker search that skips intraword underscores. */
    private fun findClosingMarker(text: String, marker: String, from: Int): Int {
        var idx = text.indexOf(marker, from)
        while (idx >= 0 && marker.startsWith("_") && isIntrawordUnderscore(text, idx)) {
            idx = text.indexOf(marker, idx + 1)
        }
        return idx
    }
}
