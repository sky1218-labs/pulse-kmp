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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkInteractionListener

/** Renders the shared [Markdown] block model (docs/DECISIONS.md (y)). Full text always rendered; callers scroll. */
@Composable
fun MarkdownView(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { Markdown.parse(markdown) }
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    val uriHandler = LocalUriHandler.current
    val linkListener = remember(haptics, uriHandler) {
        LinkInteractionListener { link ->
            if (link is LinkAnnotation.Url) {
                haptics.tap()
                try {
                    uriHandler.openUri(link.url)
                } catch (error: Throwable) {
                    // Malformed or unhandled URL in release notes: ignore.
                }
            }
        }
    }
    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) Spacer(Modifier.height(PulseTokens.Space2))
            when (block) {
                is MarkdownBlock.Heading -> Text(
                    text = inlinesToAnnotated(block.inlines, palette, linkListener),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.Bold,
                    color = palette.text,
                )

                is MarkdownBlock.Paragraph -> Text(
                    text = inlinesToAnnotated(block.inlines, palette, linkListener),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )

                is MarkdownBlock.BulletList -> Column {
                    for (item in block.items) {
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "•",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.width(PulseTokens.Space4),
                            )
                            Text(
                                text = inlinesToAnnotated(item, palette, linkListener),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                is MarkdownBlock.OrderedList -> Column {
                    block.items.forEachIndexed { index, item ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "${index + 1}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.width(PulseTokens.Space5),
                            )
                            Text(
                                text = inlinesToAnnotated(item, palette, linkListener),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                is MarkdownBlock.CodeBlock -> Text(
                    text = block.code,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = palette.text,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PulseTokens.Radius2))
                        .background(palette.interactive)
                        .padding(PulseTokens.Space3),
                )

                is MarkdownBlock.Quote -> Text(
                    text = inlinesToAnnotated(block.inlines, palette, linkListener),
                    style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                    color = palette.textMuted,
                    modifier = Modifier.padding(start = PulseTokens.Space3),
                )

                MarkdownBlock.Rule -> HorizontalDivider(color = palette.border)
            }
        }
    }
}

private fun inlinesToAnnotated(
    inlines: List<MarkdownInline>,
    palette: PulseTokens.Palette,
    linkListener: LinkInteractionListener,
): AnnotatedString =
    buildAnnotatedString { appendInlines(inlines, palette, linkListener) }

private fun AnnotatedString.Builder.appendInlines(
    inlines: List<MarkdownInline>,
    palette: PulseTokens.Palette,
    linkListener: LinkInteractionListener,
) {
    for (inline in inlines) {
        when (inline) {
            is MarkdownInline.Text -> append(inline.text)
            is MarkdownInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                appendInlines(inline.inlines, palette, linkListener)
            }
            is MarkdownInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                appendInlines(inline.inlines, palette, linkListener)
            }
            is MarkdownInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                appendInlines(inline.inlines, palette, linkListener)
            }
            is MarkdownInline.Code -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = palette.interactive),
            ) { append(inline.text) }
            is MarkdownInline.Link -> withLink(
                LinkAnnotation.Url(
                    inline.url,
                    TextLinkStyles(
                        style = SpanStyle(
                            color = palette.accentLight,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ),
                    linkInteractionListener = linkListener,
                ),
            ) { appendInlines(inline.inlines, palette, linkListener) }
        }
    }
}
