package dev.pulse.kmp.ui

import kotlinx.coroutines.launch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.pulse.kmp.data.Track
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress

/** Bounded LRU artwork cache (docs/DECISIONS.md (d)): capped by bytes; Coil has no embedded-artwork fetcher, so extraction stays manual. */
private const val MAX_ARTWORK_PX = 512

private class ArtworkLruCache(
    private val maxBytes: Int,
) : LinkedHashMap<String, Bitmap?>(64, 0.75f, true) {
    private var bytes = 0

    @Synchronized
    override fun get(key: String): Bitmap? = super.get(key)

    @Synchronized
    fun putBounded(key: String, value: Bitmap?) {
        val old = put(key, value)
        if (old != null) bytes -= old.byteCount
        if (value != null) bytes += value.byteCount
        val it = entries.iterator()
        // Bound entry count too: null (no-artwork) entries cost no bytes
        // but must not accumulate without limit.
        while ((bytes > maxBytes || size > 256) && it.hasNext()) {
            val entry = it.next()
            if (entry.key == key) continue
            entry.value?.let { b -> bytes -= b.byteCount }
            it.remove()
        }
    }

    @Synchronized
    fun contains(key: String): Boolean = containsKey(key)
}

// Cache budget scales with the device memory class: 32MB is a large
// share of a low-RAM heap, so small-memory devices get 8/16MB.
@Volatile
private var artworkCacheInstance: ArtworkLruCache? = null

private fun artworkCache(context: android.content.Context): ArtworkLruCache =
    artworkCacheInstance ?: synchronized(ArtworkLruCache::class.java) {
        artworkCacheInstance ?: run {
            val memoryClassMb = try {
                val am = context.applicationContext
                    .getSystemService(android.content.Context.ACTIVITY_SERVICE)
                    as? android.app.ActivityManager
                am?.memoryClass ?: 256
            } catch (t: Throwable) {
                256
            }
            val maxBytes = when {
                memoryClassMb <= 128 -> 8 * 1024 * 1024
                memoryClassMb <= 256 -> 16 * 1024 * 1024
                else -> 32 * 1024 * 1024
            }
            ArtworkLruCache(maxBytes).also { artworkCacheInstance = it }
        }
    }

private fun artworkCachePeek(key: String): Bitmap? = artworkCacheInstance?.get(key)

// Extraction (retriever + decode) is CPU/IO heavy; a fast scroll can
// otherwise start dozens at once on a low-end phone.
private val artworkExtractSemaphore = Semaphore(3)

// ConcurrentHashMap rejects nulls, so "no ambient colour" uses a key set.
private val ambientCache = ConcurrentHashMap<String, Color>()
private val ambientMisses = ConcurrentHashMap.newKeySet<String>()

private fun decodeArtwork(bytes: ByteArray, targetPx: Int = MAX_ARTWORK_PX): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val target = targetPx.coerceIn(64, MAX_ARTWORK_PX)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    // Sampling alone lands in [target, 2*target); scale the long edge
    // down to the target so cached bitmaps match the display bucket
    // instead of holding up to 4x the pixels.
    val longEdge = maxOf(decoded.width, decoded.height)
    if (longEdge <= target) return decoded
    val scale = target.toFloat() / longEdge.toFloat()
    val scaled = Bitmap.createScaledBitmap(
        decoded,
        (decoded.width * scale).toInt().coerceAtLeast(1),
        (decoded.height * scale).toInt().coerceAtLeast(1),
        true,
    )
    if (scaled !== decoded) decoded.recycle()
    return scaled
}

private val artworkInFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

/** Embedded artwork for [uri], memory-cached per size bucket; concurrent loads of one uri share a single extraction. */
suspend fun artworkBitmap(context: android.content.Context, uri: String, targetPx: Int = MAX_ARTWORK_PX): Bitmap? {
    val bucket = when {
        targetPx <= 160 -> 160
        targetPx <= 320 -> 320
        else -> MAX_ARTWORK_PX
    }
    val key = "$uri@$bucket"
    val cache = artworkCache(context)
    if (cache.contains(key)) return cache.get(key)
    val mine = CompletableDeferred<Bitmap?>()
    val existing = artworkInFlight.putIfAbsent(key, mine)
    if (existing != null) return existing.await()
    try {
        // NonCancellable: if the owner composable leaves mid-load, waiters
        // sharing this deferred must still get the result instead of a
        // poisoned null. Extraction is short and bounded.
        val result = withContext(kotlinx.coroutines.NonCancellable) {
            artworkExtractSemaphore.withPermit {
                withContext(Dispatchers.IO) {
                    try {
                        val retriever = MediaMetadataRetriever()
                        try {
                            if (uri.startsWith("content://")) {
                                retriever.setDataSource(context, android.net.Uri.parse(uri))
                            } else {
                                retriever.setDataSource(uri)
                            }
                            // null picture = genuinely no artwork (cacheable);
                            // an exception = transient failure (not cacheable).
                            Result.success(retriever.embeddedPicture?.let { bytes -> decodeArtwork(bytes, bucket) })
                        } finally {
                            retriever.release()
                        }
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }
                }
            }
        }
        val bitmap = result.getOrNull()
        // Only cache definitive answers; a transient read failure must not
        // become a permanent negative entry.
        if (result.isSuccess) cache.putBounded(key, bitmap)
        mine.complete(bitmap)
        return bitmap
    } catch (t: Throwable) {
        mine.complete(null)
        if (t is CancellationException) throw t
        return null
    } finally {
        artworkInFlight.remove(key, mine)
    }
}

/** Ambient colour from artwork via [AmbientColor] darkening (≥4.5:1 vs white). Null = caller uses base gradient. */
suspend fun artworkAmbientColor(context: android.content.Context, uri: String): Color? {
    ambientCache[uri]?.let { return it }
    if (uri in ambientMisses) return null
    // No bitmap (missing or transient failure): do not record a miss, a
    // later call may succeed once the file is readable again.
    val bitmap = artworkBitmap(context, uri) ?: return null
    val color = withContext(Dispatchers.IO) {
        try {
            val small = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            val pixels = IntArray(16 * 16)
            small.getPixels(pixels, 0, 16, 0, 0, 16, 16)
            for (px in pixels) {
                rSum += android.graphics.Color.red(px)
                gSum += android.graphics.Color.green(px)
                bSum += android.graphics.Color.blue(px)
            }
            val n = pixels.size.toLong()
            val darkened = AmbientColor.darkenForAmbient(
                Rgb((rSum / n).toInt(), (gSum / n).toInt(), (bSum / n).toInt()),
            )
            Color(darkened.r, darkened.g, darkened.b)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            null
        }
    }
    if (ambientCache.size + ambientMisses.size > 256) {
        ambientCache.clear()
        ambientMisses.clear()
    }
    if (color != null) ambientCache[uri] = color else ambientMisses.add(uri)
    return color
}

/** Embedded artwork, loaded off the main thread and cached per uri. */
@Composable
fun ArtworkImage(
    path: String,
    sizeDp: Int,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = PulseTokens.TrackArtRadius,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val density = LocalDensity.current
    val targetPx = with(density) { sizeDp.dp.roundToPx() }
    val bucket = when {
        targetPx <= 160 -> 160
        targetPx <= 320 -> 320
        else -> MAX_ARTWORK_PX
    }
    val bitmap by produceState<Bitmap?>(initialValue = artworkCachePeek("$path@$bucket"), path, bucket) {
        value = artworkBitmap(context, path, bucket)
    }
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .background(pulsePalette.elevated),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            androidx.compose.foundation.Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Filled.MusicNote,
                contentDescription = null,
                tint = pulsePalette.textMuted,
                modifier = Modifier.size((sizeDp / 2).dp),
            )
        }
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Press scale feedback (150ms ease-out). Pair with `indication = null` — no ripple box. */
@Composable
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(PulseTokens.MotionFastMs, easing = PulseTokens.EaseOut),
        label = "pressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun EqualizerBars(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "eq")
    Row(
        modifier = modifier.height(16.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        for (i in 0 until 3) {
            val fraction by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(420 + i * 140, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "eq$i",
            )
            Box(
                Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .graphicsLayer {
                        scaleY = fraction
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .background(color, RoundedCornerShape(1.dp)),
            )
        }
    }
}

/**
 * Single-line text that scrolls (marquee) only when it overflows its
 * container; short text keeps its static alignment (docs/DECISIONS.md
 * (ag)). Overflow is measured explicitly: basicMarquee measures content
 * with unbounded width, so pairing it with fillMaxWidth + centered text
 * would left-align short titles. The full text is the content
 * description, so assistive tech never hears a truncation. Clicks belong
 * to the caller — basicMarquee does not support pointer input.
 */
@Composable
fun MarqueeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
) {
    BoxWithConstraints(modifier) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val availablePx = with(density) { maxWidth.toPx() }
        val textWidthPx = remember(text, style, density) {
            measurer.measure(AnnotatedString(text), style, maxLines = 1, softWrap = false).size.width
        }
        val semantics = Modifier.clearAndSetSemantics { contentDescription = text }
        if (textWidthPx <= availablePx + 1f) {
            Text(
                text,
                style = style,
                color = color,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.fillMaxWidth().then(semantics),
            )
        } else {
            Text(
                text,
                style = style,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier
                    .fillMaxWidth()
                    .basicMarquee(
                        iterations = Int.MAX_VALUE,
                        repeatDelayMillis = 1_500,
                        initialDelayMillis = 1_200,
                        spacing = MarqueeSpacing(48.dp),
                        velocity = 50.dp,
                    )
                    .then(semantics),
            )
        }
    }
}

@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean = false,
    menuLabel: String = "menu",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onMenu: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(PulseTokens.TrackRowHeight)
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = PulseTokens.Space4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(track.playableUri, PulseTokens.TrackArtSize.value.toInt())
        Spacer(Modifier.width(PulseTokens.Space3))
        Column(Modifier.weight(1f)) {
            Text(
                track.displayTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isCurrent) pulsePalette.accentLight else pulsePalette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(track.artist, formatDuration(track.durationMs)).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall.tabular,
                color = pulsePalette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isCurrent && isPlaying) {
            EqualizerBars(PulseTokens.Accent)
            Spacer(Modifier.width(PulseTokens.Space2))
        }
        PulseIconButton(onClick = { onMenu() }) {
            Icon(Icons.Filled.MoreVert, contentDescription = menuLabel, tint = pulsePalette.textMuted)
        }
    }
}

/** Wheel picker (0..[maxValue]); the centred item is the value. */
@Composable
fun WheelPicker(
    value: Int,
    maxValue: Int,
    label: String,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    itemHeight: Dp = PulseTokens.MinTouchTarget,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = value.coerceIn(0, maxValue))
    val fling = rememberSnapFlingBehavior(listState)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(listState) {
        var first = true
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                if (index in 0..maxValue) {
                    // Initial emission is not a user move — stay silent.
                    if (!first) haptics.sliderTick()
                    first = false
                    onValueChange(index)
                }
            }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(PulseTokens.Space2))
        Box(Modifier.height(itemHeight * 3)) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clip(RoundedCornerShape(PulseTokens.Radius1))
                    .background(palette.interactive),
            )
            LazyColumn(
                state = listState,
                flingBehavior = fling,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = itemHeight),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(maxValue + 1) { index ->
                    val selected = index == value
                    Box(
                        Modifier.fillMaxWidth().height(itemHeight)
                            // Tap a visible value to roll to it; detent ticks fire as it passes.
                            .pulseClickable(kind = HapticKind.SLIDER_TICK) {
                                scope.launch { listState.animateScrollToItem(index) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            index.toString().padStart(2, '0'),
                            style = MaterialTheme.typography.titleLarge.tabular,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) palette.text else palette.textMuted,
                        )
                    }
                }
            }
        }
    }
}



/** App-wide slider sharing the seek bar's thin-line visuals (docs/DECISIONS.md (r)). [onValueChange] is continuous; [onValueChangeFinished] commits once on release (AGENTS.md). */
@Composable
fun PulseSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    onValueChangeCancelled: (() -> Unit)? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    PulseThinSlider(
        value = value,
        valueRange = valueRange,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        onValueChangeCancelled = onValueChangeCancelled,
        modifier = modifier,
        enabled = enabled,
        contentDescription = contentDescription,
    )
}

/** Seek bar; thin wrapper over [PulseThinSlider] (docs/DECISIONS.md (q), (r)). */
@Composable
fun PulseSeekBar(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onValueChangeCancelled: (() -> Unit)? = null,
) {
    PulseThinSlider(
        value = value,
        valueRange = valueRange,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        onValueChangeCancelled = onValueChangeCancelled,
        modifier = modifier,
        enabled = true,
        contentDescription = contentDescription,
    )
}

/**
 * Shared thin-line slider core (docs/DECISIONS.md (q), (r)). Built on foundation
 * gestures: M3 Slider APIs are deprecated/drifting. Commit-on-release (AGENTS.md);
 * TalkBack via progress semantics.
 */
@Composable
private fun PulseThinSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    onValueChangeCancelled: (() -> Unit)? = null,
) {
    val palette = pulsePalette
    // Tick on grab/release only — never while scrubbing. rememberUpdatedState
    // keeps the gesture lambda current when the Settings toggle flips.
    val haptics = rememberPulseHaptics()
    val hapticsState = androidx.compose.runtime.rememberUpdatedState(haptics)
    // The gesture lambda below is keyed only by valueRange; always call the
    // latest callbacks or a second drag commits against stale captured state.
    val onValueChangeState = androidx.compose.runtime.rememberUpdatedState(onValueChange)
    val onFinishedState = androidx.compose.runtime.rememberUpdatedState(onValueChangeFinished)
    val onCancelledState = androidx.compose.runtime.rememberUpdatedState(onValueChangeCancelled)
    var dragging by remember { mutableStateOf(false) }
    val trackHeight by animateDpAsState(
        targetValue = if (dragging) PulseTokens.SeekTrackHeightActive else PulseTokens.SeekTrackHeight,
        animationSpec = tween(PulseTokens.MotionFastMs, easing = PulseTokens.EaseOut),
        label = "seekTrackHeight",
    )
    val thumbSize by animateDpAsState(
        targetValue = if (dragging) PulseTokens.SeekThumbSizeActive else PulseTokens.SeekThumbSize,
        animationSpec = tween(PulseTokens.MotionFastMs, easing = PulseTokens.EaseOut),
        label = "seekThumbSize",
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (dragging) PulseTokens.SeekHaloAlpha else 0f,
        animationSpec = tween(PulseTokens.MotionFastMs, easing = PulseTokens.EaseOut),
        label = "seekHalo",
    )
    val rangeStart = valueRange.start
    val rangeSpan = (valueRange.endInclusive - rangeStart).coerceAtLeast(0.0001f)
    val fraction = ((value - rangeStart) / rangeSpan).coerceIn(0f, 1f)
    val fillColor = if (enabled) palette.sliderFill else palette.textFaint

    BoxWithConstraints(
        modifier
            .height(PulseTokens.MinTouchTarget)
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    range = valueRange,
                )
                setProgress { target ->
                    if (!enabled) {
                        false
                    } else {
                        hapticsState.value.sliderRelease()
                        onValueChangeState.value(target.coerceIn(valueRange.start, valueRange.endInclusive))
                        onFinishedState.value?.invoke()
                        true
                    }
                }
            }
            .then(
                if (!enabled) {
                    Modifier
                } else {
                    Modifier.pointerInput(valueRange) {
                        fun report(x: Float) {
                            // Map x via thumb-centre travel so thumb tracks finger.
                            val thumbPx = PulseTokens.SeekThumbSizeActive.toPx()
                            val usable = (size.width - thumbPx).coerceAtLeast(1f)
                            val f = ((x - thumbPx / 2f) / usable).coerceIn(0f, 1f)
                            onValueChangeState.value(rangeStart + f * rangeSpan)
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val slop = viewConfiguration.touchSlop
                            var started = false
                            var completed = false
                            var cancelled = false
                            try {
                                // Decide direction before consuming: a mostly
                                // vertical move belongs to the scrolling parent,
                                // so settings lists can still scroll over a slider.
                                var change = down
                                while (!started) {
                                    val event = awaitPointerEvent()
                                    change = event.changes.firstOrNull() ?: return@awaitEachGesture
                                    if (change.changedToUpIgnoreConsumed() && change.isConsumed) {
                                        // System cancelled the gesture: no tap
                                        // report, no finished callback.
                                        return@awaitEachGesture
                                    }
                                    if (!change.pressed) {
                                        // Plain tap: jump to the tapped value.
                                        down.consume()
                                        dragging = true
                                        hapticsState.value.sliderTick()
                                        report(change.position.x)
                                        started = true
                                        break
                                    }
                                    val dx = change.position.x - down.position.x
                                    val dy = change.position.y - down.position.y
                                    if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                                        return@awaitEachGesture
                                    }
                                    if (kotlin.math.abs(dx) > slop) {
                                        down.consume()
                                        change.consume()
                                        dragging = true
                                        hapticsState.value.sliderTick()
                                        report(change.position.x)
                                        started = true
                                    }
                                }
                                if (change.pressed) {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val c = event.changes.firstOrNull() ?: break
                                        if (c.changedToUpIgnoreConsumed() && c.isConsumed) {
                                            cancelled = true
                                            break
                                        }
                                        if (c.pressed) {
                                            c.consume()
                                            report(c.position.x)
                                        } else {
                                            break
                                        }
                                    }
                                }
                                if (!cancelled) {
                                    completed = true
                                    hapticsState.value.sliderRelease()
                                    onFinishedState.value?.invoke()
                                }
                            } finally {
                                dragging = false
                                // Cancelled mid-drag: roll the caller's draft back.
                                if (started && !completed) onCancelledState.value?.invoke()
                            }
                        }
                    }
                },
            ),
    ) {
        val width = maxWidth
        val usable = (width - thumbSize).coerceAtLeast(0.dp)
        val thumbLeft = usable * fraction
        val fillWidth = thumbLeft + thumbSize / 2
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth()
                .height(trackHeight)
                .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                .background(palette.sliderTrack),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .width(fillWidth)
                .height(trackHeight)
                .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                .background(fillColor),
        )
        if (haloAlpha > 0f) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = thumbLeft - (PulseTokens.SeekHaloSize - thumbSize) / 2)
                    .size(PulseTokens.SeekHaloSize)
                    .clip(CircleShape)
                    .background(fillColor.copy(alpha = haloAlpha)),
            )
        }
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = thumbLeft)
                .size(thumbSize)
                .clip(CircleShape)
                .background(fillColor),
        )
    }
}

/** App-wide text field: label above, neutral fill, accent only on focus border/cursor. */
@Composable
fun PulseTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    showClear: Boolean = false,
    clearLabel: String = "clear",
    autoFocus: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: (() -> Unit)? = null,
) {
    val palette = pulsePalette
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            try { focusRequester.requestFocus() } catch (t: Throwable) { /* best effort */ }
        }
    }
    Column(modifier) {
        if (label != null) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.text,
            )
            Spacer(Modifier.height(PulseTokens.Space2))
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder?.let { { Text(it, color = palette.textHint) } },
            leadingIcon = leadingIcon,
            trailingIcon = if (showClear && value.isNotEmpty()) {
                {
                    PulseIconButton(onClick = { onValueChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = clearLabel, tint = palette.textMuted)
                    }
                }
            } else {
                null
            },
            singleLine = true,
            shape = RoundedCornerShape(PulseTokens.Radius2),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = palette.text,
                unfocusedTextColor = palette.text,
                focusedContainerColor = palette.interactive,
                unfocusedContainerColor = palette.interactive,
                disabledContainerColor = palette.interactive,
                cursorColor = PulseTokens.Accent,
                focusedBorderColor = PulseTokens.Accent,
                unfocusedBorderColor = palette.border,
                focusedLeadingIconColor = palette.textSecondary,
                unfocusedLeadingIconColor = palette.textMuted,
                focusedTrailingIconColor = palette.textSecondary,
                unfocusedTrailingIconColor = palette.textMuted,
            ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = imeAction),
            keyboardActions = KeyboardActions(
                onDone = { onImeAction?.invoke() },
                onGo = { onImeAction?.invoke() },
                onSearch = { onImeAction?.invoke() },
                onSend = { onImeAction?.invoke() },
            ),
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        )
    }
}

/** Neutral dialog surface (Geist: hairline border, no blue wash). */
@Composable
fun PulseDialogSurface(content: @Composable () -> Unit) {
    val palette = pulsePalette
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .imePadding()
            .clip(RoundedCornerShape(PulseTokens.RadiusDialog))
            .background(palette.elevated)
            .border(1.dp, palette.border, RoundedCornerShape(PulseTokens.RadiusDialog))
            .verticalScroll(rememberScrollState())
            .padding(PulseTokens.Space5),
    ) { content() }
}

/** Shared sort dialog (Home / Playlists / PlaylistDetail). */
@Composable
fun PulseSortDialog(
    vm: AppViewModel,
    title: String,
    options: List<Pair<String, String>>,
    selectedKey: String,
    ascending: Boolean,
    showDirectionButtons: Boolean,
    onSelect: (String) -> Unit,
    onDirection: ((Boolean) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    Dialog(onDismissRequest = { haptics.tap(); onDismiss() }) {
        PulseDialogSurface {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = palette.text,
            )
            Spacer(Modifier.height(PulseTokens.Space3))
            Column(
                Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                for ((key, label) in options) {
                    val selected = key == selectedKey
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = PulseTokens.MinTouchTarget)
                            .clip(RoundedCornerShape(PulseTokens.Radius2))
                            .background(if (selected) palette.interactive else Color.Transparent)
                            .semantics {
                                role = Role.RadioButton
                                this.selected = selected
                            }
                            .pulseClickable { onSelect(key) }
                            .padding(horizontal = PulseTokens.Space3),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = palette.text,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Text(
                                if (ascending) "↑" else "↓",
                                color = palette.accentLight,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Spacer(Modifier.width(PulseTokens.Space2))
                            Icon(Icons.Filled.Check, contentDescription = null, tint = PulseTokens.Accent)
                        }
                    }
                }
            }
            if (showDirectionButtons && onDirection != null) {
                Spacer(Modifier.height(PulseTokens.Space3))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space2)) {
                    for ((asc, label) in listOf(true to vm.t("sortAscending"), false to vm.t("sortDescending"))) {
                        val selected = ascending == asc
                        Box(
                            Modifier
                                .weight(1f)
                                .heightIn(min = PulseTokens.MinTouchTarget)
                                .clip(RoundedCornerShape(PulseTokens.Radius2))
                                .background(if (selected) palette.interactive else Color.Transparent)
                                .border(
                                    1.dp,
                                    // Neutral segmented look, not an accent chip.
                                    if (selected) palette.text else palette.border,
                                    RoundedCornerShape(PulseTokens.Radius2),
                                )
                                .semantics {
                                    role = Role.RadioButton
                                    this.selected = selected
                                }
                                .pulseClickable { onDirection(asc) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = palette.text,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(PulseTokens.Space4))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PulseTextButton(onClick = { onDismiss() }) { Text(vm.t("close")) }
            }
        }
    }
}

@Composable
fun MenuItem(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val palette = pulsePalette
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = PulseTokens.MinTouchTarget)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .pulseClickable { onClick() }
            .padding(horizontal = PulseTokens.Space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (danger) MaterialTheme.colorScheme.error else palette.textSecondary,
        )
        Spacer(Modifier.width(PulseTokens.Space4))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) MaterialTheme.colorScheme.error else palette.text,
        )
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    val palette = pulsePalette
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = palette.textSecondary, modifier = Modifier.width(72.dp))
        Text(value, color = palette.text, modifier = Modifier.weight(1f))
    }
}

/** Shared ⋮ track menu; one dialog host, sub-pages switch inside it so the dim never flashes. */
@Composable
fun TrackMenuHost(
    vm: AppViewModel,
    track: Track,
    playlistId: String?,
    onDismiss: () -> Unit,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    // 0 = menu, 1 = pick playlist, 2 = info, 3 = delete file.
    var page by remember { mutableStateOf(0) }
    var deleting by remember { mutableStateOf(false) }
    val liveTrack = tracks.find { it.id == track.id } ?: track
    val deleteConsent by vm.deleteConsent.collectAsStateWithLifecycle()
    // Keep this dialog up until the system delete-consent dialog replaces
    // it (or the track is gone): closing first flashed the bare list for a
    // frame between the two dialogs (docs/DECISIONS.md (ap)).
    LaunchedEffect(deleting, deleteConsent, tracks) {
        if (deleting && (deleteConsent != null || tracks.none { it.id == track.id })) {
            onDismiss()
        }
    }
    // Direct-delete failure leaves the track in place: re-enable the button
    // instead of leaving the dialog stuck in its deleting state.
    LaunchedEffect(deleting) {
        if (deleting) {
            kotlinx.coroutines.delay(4_000L)
            deleting = false
        }
    }

    AlertDialog(
        onDismissRequest = { haptics.tap(); if (page != 0) page = 0 else onDismiss() },
        containerColor = palette.elevated,
        shape = RoundedCornerShape(PulseTokens.RadiusDialog),
        title = {
            when (page) {
                1 -> Text(vm.t("playlist"), color = palette.text)
                2 -> Text(vm.t("trackInfo"), color = palette.text)
                3 -> Text(vm.t("deleteFile"), color = palette.text)
                else -> MarqueeText(
                    liveTrack.displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.text,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                when (page) {
                    1 -> {
                        if (playlists.isEmpty()) {
                            Text(vm.t("playlistsEmptyHint"), color = palette.textSecondary)
                        }
                        for (playlist in playlists) {
                            PulseTextButton(onClick = {
                                vm.addToPlaylist(playlist.id, liveTrack)
                                onDismiss()
                                vm.showToast(vm.t("songsAdded", 1))
                            }) { Text(playlist.name) }
                        }
                    }
                    2 -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InfoRow(vm.t("sortTitle"), liveTrack.displayTitle)
                        if (liveTrack.artist.isNotBlank()) InfoRow(vm.t("sortArtist"), liveTrack.artist)
                        if (liveTrack.album.isNotBlank()) InfoRow(vm.t("sortAlbum"), liveTrack.album)
                        InfoRow(vm.t("infoDuration"), formatDuration(liveTrack.durationMs))
                        InfoRow(vm.t("infoSize"), "%.1f MB".format(liveTrack.fileSizeBytes / (1024.0 * 1024.0)))
                        if (liveTrack.addedAt > 0) {
                            InfoRow(vm.t("infoAdded"), DateFormat.getDateInstance().format(Date(liveTrack.addedAt)))
                        }
                        InfoRow(vm.t("infoPath"), liveTrack.path)
                    }
                    3 -> Text(
                        "${liveTrack.displayTitle}\n\n${vm.t("deleteFileConfirm")}",
                        color = palette.textSecondary,
                    )
                    else -> {
                        MenuItem(Icons.Filled.PlayArrow, vm.t("playNext")) {
                            vm.playNext(liveTrack); onDismiss(); vm.showToast(vm.t("queuedNext"))
                        }
                        MenuItem(Icons.Filled.QueueMusic, vm.t("addToQueue")) {
                            vm.addToQueue(liveTrack); onDismiss(); vm.showToast(vm.t("queuedAdded"))
                        }
                        MenuItem(Icons.Filled.QueueMusic, vm.t("addToPlaylist")) { page = 1 }
                        MenuItem(
                            if (liveTrack.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            if (liveTrack.favorite) vm.t("removeFavorite") else vm.t("addFavorite"),
                        ) {
                            vm.toggleFavorite(liveTrack.id); onDismiss()
                        }
                        MenuItem(Icons.Filled.Info, vm.t("trackInfo")) { page = 2 }
                        if (playlistId != null) {
                            MenuItem(Icons.Filled.RemoveCircleOutline, vm.t("removeFromPlaylist")) {
                                vm.removeFromPlaylist(playlistId, liveTrack.id); onDismiss()
                            }
                        }
                        MenuItem(Icons.Filled.Delete, vm.t("deleteFile"), danger = true) { page = 3 }
                        MenuItem(Icons.Filled.Delete, vm.t("removeFromLibrary"), danger = true) {
                            vm.removeTrackFromLibrary(liveTrack.id); onDismiss(); vm.showToast(vm.t("musicDeleted"))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (page == 3) {
                PulseTextButton(kind = HapticKind.REJECT, enabled = !deleting, onClick = {
                    deleting = true
                    vm.requestDeleteFile(liveTrack)
                }) { Text(vm.t("delete"), color = MaterialTheme.colorScheme.error) }
            } else {
                PulseTextButton(onClick = { onDismiss() }) { Text(vm.t("close")) }
            }
        },
        dismissButton = {
            when {
                page == 3 -> PulseTextButton(onClick = { page = 0 }) { Text(vm.t("cancel")) }
                page != 0 -> PulseTextButton(onClick = { page = 0 }) { Text(vm.t("back")) }
            }
        },
    )
}


/** App switch. Unchecked state must stay visible on black: bright track, light thumb, visible border. */
@Composable
fun PulseSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { handler ->
            { nowOn: Boolean -> haptics.toggle(nowOn); handler(nowOn) }
        },
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = PulseTokens.Accent,
            checkedBorderColor = PulseTokens.Accent,
            uncheckedThumbColor = palette.switchThumbOff,
            uncheckedTrackColor = palette.switchOff,
            uncheckedBorderColor = palette.textHint,
            disabledCheckedThumbColor = Color.White,
            disabledCheckedTrackColor = palette.textFaint,
            disabledUncheckedThumbColor = palette.textMuted,
            disabledUncheckedTrackColor = palette.interactive,
            disabledUncheckedBorderColor = palette.border,
        ),
    )
}

/** Speed presets on one row — scrolls horizontally, never wraps. Custom speeds via slider. */
@Composable
fun PulseSpeedChips(
    presets: List<Float>,
    selected: Float,
    label: (Float) -> String,
    onSelect: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = pulsePalette
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (preset in presets) {
            val isSelected = kotlin.math.abs(selected - preset) < 0.02f
            Box(
                Modifier
                    .heightIn(min = PulseTokens.MinTouchTarget)
                    .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                    .background(if (isSelected) palette.interactive else Color.Transparent)
                    .border(
                        1.dp,
                        if (isSelected) PulseTokens.Accent else palette.border,
                        RoundedCornerShape(PulseTokens.RadiusPill),
                    )
                    .semantics {
                        role = Role.RadioButton
                        this.selected = isSelected
                    }
                    .pulseClickable { onSelect(preset) }
                    .padding(horizontal = PulseTokens.Space4),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(preset),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) palette.accentLight else palette.text,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
