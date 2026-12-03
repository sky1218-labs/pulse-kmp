package dev.pulse.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * Renders the shared [Markdown] block model (GitHub Release notes in
 * the update dialog, v1.0.8 — docs/DECISIONS.md (y)). Headings,
 * paragraphs, bullet/ordered lists, quotes, code blocks and rules
 * get real typography; inline bold/italic/strike/code/links become
 * spans (links are tappable). The full text is always rendered —
 * callers put this in a scrollable container instead of truncating.
 */
@Composable
fun MarkdownView(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { Markdown.parse(markdown) }
    val palette = pulsePalette
    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) Spacer(Modifier.height(PulseTokens.Space2))
            when (block) {
                is MdBlock.Heading -> Text(
                    text = inlinesToAnnotated(block.inlines, palette),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.Bold,
                    color = palette.text,
                )

                is MdBlock.Paragraph -> Text(
                    text = inlinesToAnnotated(block.inlines, palette),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )

                is MdBlock.BulletList -> Column {
                    for (item in block.items) {
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "•",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.width(16.dp),
                            )
                            Text(
                                text = inlinesToAnnotated(item, palette),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                is MdBlock.OrderedList -> Column {
                    block.items.forEachIndexed { n, item ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "${n + 1}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.width(24.dp),
                            )
                            Text(
                                text = inlinesToAnnotated(item, palette),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                is MdBlock.CodeBlock -> Text(
                    text = block.code,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = palette.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PulseTokens.Radius2))
                        .background(palette.interactive)
                        .padding(PulseTokens.Space3),
                )

                is MdBlock.Quote -> Text(
                    text = inlinesToAnnotated(block.inlines, palette),
                    style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                    color = palette.textMuted,
                    modifier = Modifier.padding(start = PulseTokens.Space3),
                )

                MdBlock.Rule -> HorizontalDivider(color = palette.border)
            }
        }
    }
}

private fun inlinesToAnnotated(inlines: List<MdInline>, palette: PulseTokens.Palette): AnnotatedString =
    buildAnnotatedString { appendInlines(inlines, palette) }

private fun AnnotatedString.Builder.appendInlines(inlines: List<MdInline>, palette: PulseTokens.Palette) {
    for (inline in inlines) {
        when (inline) {
            is MdInline.Text -> append(inline.text)
            is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                appendInlines(inline.inlines, palette)
            }
            is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                appendInlines(inline.inlines, palette)
            }
            is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                appendInlines(inline.inlines, palette)
            }
            is MdInline.Code -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = palette.interactive),
            ) { append(inline.text) }
            is MdInline.Link -> withLink(
                LinkAnnotation.Url(
                    inline.url,
                    TextLinkStyles(
                        style = SpanStyle(
                            color = PulseTokens.Accent,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ),
                ),
            ) { appendInlines(inline.inlines, palette) }
        }
    }
}
