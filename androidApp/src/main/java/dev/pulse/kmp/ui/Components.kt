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
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.semantics.stateDescription

private const val MAX_ARTWORK_PX = 512
private const val MAX_ARTWORK_CACHE_ENTRIES = 256
private const val AMBIENT_SAMPLE_SIZE_PX = 16

/** Size bucket for artwork decode/cache keys, so rows share one bitmap per bucket. */
private fun artworkBucketPx(targetPx: Int): Int = when {
    targetPx <= 160 -> 160
    targetPx <= 320 -> 320
    else -> MAX_ARTWORK_PX
}

/** Bounded LRU artwork cache (DECISIONS (d)): capped by bytes; extraction stays manual (no embedded-artwork fetcher). */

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
        val iterator = entries.iterator()
        // Bound entry count too: null (no-artwork) entries cost no bytes.
        while ((bytes > maxBytes || size > MAX_ARTWORK_CACHE_ENTRIES) && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key == key) continue
            entry.value?.let { bitmap -> bytes -= bitmap.byteCount }
            iterator.remove()
        }
    }

    @Synchronized
    fun contains(key: String): Boolean = containsKey(key)
}

// Cache budget scales with memory class; 32MB is a large share of a low-RAM heap.
@Volatile
private var artworkCacheInstance: ArtworkLruCache? = null

private fun artworkCache(context: android.content.Context): ArtworkLruCache =
    artworkCacheInstance ?: synchronized(ArtworkLruCache::class.java) {
        artworkCacheInstance ?: run {
            val memoryClassMb = try {
                val activityManager = context.applicationContext
                    .getSystemService(android.content.Context.ACTIVITY_SERVICE)
                    as? android.app.ActivityManager
                activityManager?.memoryClass ?: 256
            } catch (error: Throwable) {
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

// Extraction is CPU/IO heavy; a fast scroll must not start dozens at once.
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
    val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions) ?: return null
    // Sampling lands in [target, 2*target); scale down so the cache holds no excess pixels.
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
    val bucketPx = artworkBucketPx(targetPx)
    val key = "$uri@$bucketPx"
    val cache = artworkCache(context)
    if (cache.contains(key)) return cache.get(key)
    val mine = CompletableDeferred<Bitmap?>()
    val existing = artworkInFlight.putIfAbsent(key, mine)
    if (existing != null) return existing.await()
    try {
        // NonCancellable: waiters sharing this deferred must not get a poisoned null if the owner leaves.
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
                            // Null picture = no artwork (cacheable); exception = transient (not cacheable).
                            Result.success(retriever.embeddedPicture?.let { bytes -> decodeArtwork(bytes, bucketPx) })
                        } finally {
                            retriever.release()
                        }
                    } catch (error: Throwable) {
                        Result.failure(error)
                    }
                }
            }
        }
        val bitmap = result.getOrNull()
        // Only cache definitive answers, never a transient failure.
        if (result.isSuccess) cache.putBounded(key, bitmap)
        mine.complete(bitmap)
        return bitmap
    } catch (error: Throwable) {
        mine.complete(null)
        if (error is CancellationException) throw error
        return null
    } finally {
        artworkInFlight.remove(key, mine)
    }
}

/** Ambient colour from artwork via [AmbientColor] darkening (≥4.5:1 vs white). Null = caller uses base gradient. */
suspend fun artworkAmbientColor(context: android.content.Context, uri: String): Color? {
    ambientCache[uri]?.let { return it }
    if (uri in ambientMisses) return null
    // No bitmap: do not record a miss; a later call may succeed.
    val bitmap = artworkBitmap(context, uri) ?: return null
    val color = withContext(Dispatchers.IO) {
        try {
            val small = Bitmap.createScaledBitmap(bitmap, AMBIENT_SAMPLE_SIZE_PX, AMBIENT_SAMPLE_SIZE_PX, true)
            var redSum = 0L
            var greenSum = 0L
            var blueSum = 0L
            val pixels = IntArray(AMBIENT_SAMPLE_SIZE_PX * AMBIENT_SAMPLE_SIZE_PX)
            small.getPixels(pixels, 0, AMBIENT_SAMPLE_SIZE_PX, 0, 0, AMBIENT_SAMPLE_SIZE_PX, AMBIENT_SAMPLE_SIZE_PX)
            for (pixel in pixels) {
                redSum += android.graphics.Color.red(pixel)
                greenSum += android.graphics.Color.green(pixel)
                blueSum += android.graphics.Color.blue(pixel)
            }
            val pixelCount = pixels.size.toLong()
            val darkened = AmbientColor.darkenForAmbient(
                Rgb((redSum / pixelCount).toInt(), (greenSum / pixelCount).toInt(), (blueSum / pixelCount).toInt()),
            )
            Color(darkened.red, darkened.green, darkened.blue)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            null
        }
    }
    if (ambientCache.size + ambientMisses.size > MAX_ARTWORK_CACHE_ENTRIES) {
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
    val bucketPx = artworkBucketPx(targetPx)
    // Keyed by path so a track change resets to the cache peek/placeholder
    // instead of showing the previous track's artwork while loading.
    var bitmap by remember(path, bucketPx) {
        mutableStateOf(artworkCachePeek("$path@$bucketPx"))
    }
    val currentPath by androidx.compose.runtime.rememberUpdatedState(path)
    LaunchedEffect(path, bucketPx) {
        val loadedBitmap = artworkBitmap(context, path, bucketPx)
        // A slow load for the previous track must not overwrite the new one.
        if (currentPath == path) bitmap = loadedBitmap
    }
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .background(pulsePalette.elevated),
        contentAlignment = Alignment.Center,
    ) {
        val loadedBitmap = bitmap
        if (loadedBitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = loadedBitmap.asImageBitmap(),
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

fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSeconds = durationMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

/** Press scale feedback. Pair with `indication = null` — no ripple box. */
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
        modifier = modifier.height(PulseTokens.EqualizerHeight),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        for (barIndex in 0 until 3) {
            val fraction by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(420 + barIndex * 140, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "equalizerBar$barIndex",
            )
            Box(
                Modifier
                    .width(PulseTokens.EqualizerBarWidth)
                    .height(PulseTokens.EqualizerHeight)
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
 * Marquee only on overflow (DECISIONS (ag)); short text keeps its alignment.
 * Overflow is measured explicitly because basicMarquee measures unbounded,
 * which would left-align short centred titles. Clicks belong to the caller.
 */
@Composable
fun MarqueeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    isCentered: Boolean = false,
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
                textAlign = if (isCentered) TextAlign.Center else TextAlign.Start,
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
                        spacing = MarqueeSpacing(PulseTokens.Space7),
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
    nowPlayingLabel: String = "",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onMenu: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .testTag("home_track_row")
            .fillMaxWidth()
            .height(PulseTokens.TrackRowHeight)
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = PulseTokens.Space4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // One TalkBack stop for the track itself; the menu button stays
        // a separate stop outside this merged region.
        Row(
            Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {
                    this.contentDescription = listOf(
                        track.displayTitle,
                        track.artist,
                        formatDuration(track.durationMs),
                        if (isCurrent && isPlaying) nowPlayingLabel else "",
                    ).filter { it.isNotBlank() }.joinToString(", ")
                    this.selected = isCurrent
                },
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
        var isFirstEmission = true
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                if (index in 0..maxValue) {
                    // Initial emission is not a user move: no tick, and
                    // never write the initial index back over the caller.
                    if (isFirstEmission) {
                        isFirstEmission = false
                    } else {
                        haptics.sliderTick()
                        onValueChange(index)
                    }
                }
            }
    }
    // External value changes roll the wheel to match; user scrolls
    // already agree with value, so this does not fight the gesture.
    LaunchedEffect(value) {
        val target = value.coerceIn(0, maxValue)
        if (!listState.isScrollInProgress && listState.firstVisibleItemIndex != target) {
            listState.scrollToItem(target)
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
                    val isSelected = index == value
                    Box(
                        Modifier.fillMaxWidth().height(itemHeight)
                            .semantics {
                                this.selected = isSelected
                                this.contentDescription = label + " " + index.toString()
                            }
                            // Tap a visible value to roll to it; detent ticks fire as it passes.
                            .pulseClickable(kind = HapticKind.SLIDER_TICK) {
                                scope.launch { listState.animateScrollToItem(index) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            index.toString().padStart(2, '0'),
                            style = MaterialTheme.typography.titleLarge.tabular,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) palette.text else palette.textMuted,
                        )
                    }
                }
            }
        }
    }
}


/** App-wide slider (DECISIONS (r)); [onValueChangeFinished] commits once on release. */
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

// Ranges wider than this are millisecond seek bars, spoken as time.
private const val SEEK_RANGE_THRESHOLD = 10f

/**
 * Thin-line slider core (DECISIONS (q), (r)) on foundation gestures, since
 * M3 Slider APIs are deprecated/drifting. Commit-on-release; TalkBack via semantics.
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
    // Tick on grab/release only — never while scrubbing.
    val haptics = rememberPulseHaptics()
    val hapticsState = androidx.compose.runtime.rememberUpdatedState(haptics)
    // Gesture is unkeyed; latest callbacks and range avoid stale captures.
    val onValueChangeState = androidx.compose.runtime.rememberUpdatedState(onValueChange)
    val onFinishedState = androidx.compose.runtime.rememberUpdatedState(onValueChangeFinished)
    val onCancelledState = androidx.compose.runtime.rememberUpdatedState(onValueChangeCancelled)
    // Range read through updated state so a duration change mid-drag
    // does not restart the gesture and cancel the scrub.
    val valueRangeState = androidx.compose.runtime.rememberUpdatedState(valueRange)
    var isDragging by remember { mutableStateOf(false) }
    val trackHeight by animateDpAsState(
        targetValue = if (isDragging) PulseTokens.SeekTrackHeightActive else PulseTokens.SeekTrackHeight,
        animationSpec = tween(PulseTokens.MotionFastMs, easing = PulseTokens.EaseOut),
        label = "seekTrackHeight",
    )
    val thumbSize by animateDpAsState(
        targetValue = if (isDragging) PulseTokens.SeekThumbSizeActive else PulseTokens.SeekThumbSize,
        animationSpec = tween(PulseTokens.MotionFastMs, easing = PulseTokens.EaseOut),
        label = "seekThumbSize",
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (isDragging) PulseTokens.SeekHaloAlpha else 0f,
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
                // Speak time or percent, not raw milliseconds/floats.
                this.stateDescription = if (rangeSpan > SEEK_RANGE_THRESHOLD) {
                    formatDuration(value.toLong()) + " / " + formatDuration(valueRange.endInclusive.toLong())
                } else {
                    (fraction * 100f).toInt().toString() + "%"
                }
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
                    Modifier.pointerInput(Unit) {
                        fun report(x: Float) {
                            // Map x via thumb-centre travel so thumb tracks finger.
                            val thumbPx = PulseTokens.SeekThumbSizeActive.toPx()
                            val usableWidthPx = (size.width - thumbPx).coerceAtLeast(1f)
                            val fraction = ((x - thumbPx / 2f) / usableWidthPx).coerceIn(0f, 1f)
                            val latestRange = valueRangeState.value
                            val latestSpan = (latestRange.endInclusive - latestRange.start).coerceAtLeast(0.0001f)
                            onValueChangeState.value(latestRange.start + fraction * latestSpan)
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val slop = viewConfiguration.touchSlop
                            var hasStarted = false
                            var hasCompleted = false
                            var isCancelled = false
                            try {
                                // Mostly-vertical moves belong to the scrolling parent.
                                var change = down
                                while (!hasStarted) {
                                    val event = awaitPointerEvent()
                                    change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                    if (change.changedToUpIgnoreConsumed() && change.isConsumed) {
                                        // System cancelled: no tap report, no finished callback.
                                        return@awaitEachGesture
                                    }
                                    if (!change.pressed) {
                                        down.consume()
                                        isDragging = true
                                        hapticsState.value.sliderTick()
                                        report(change.position.x)
                                        hasStarted = true
                                        break
                                    }
                                    val deltaX = change.position.x - down.position.x
                                    val deltaY = change.position.y - down.position.y
                                    if (kotlin.math.abs(deltaY) > slop && kotlin.math.abs(deltaY) > kotlin.math.abs(deltaX)) {
                                        return@awaitEachGesture
                                    }
                                    if (kotlin.math.abs(deltaX) > slop) {
                                        down.consume()
                                        change.consume()
                                        isDragging = true
                                        hapticsState.value.sliderTick()
                                        report(change.position.x)
                                        hasStarted = true
                                    }
                                }
                                if (change.pressed) {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (change.changedToUpIgnoreConsumed() && change.isConsumed) {
                                            isCancelled = true
                                            break
                                        }
                                        if (change.pressed) {
                                            change.consume()
                                            report(change.position.x)
                                        } else {
                                            break
                                        }
                                    }
                                }
                                if (!isCancelled) {
                                    hasCompleted = true
                                    hapticsState.value.sliderRelease()
                                    onFinishedState.value?.invoke()
                                }
                            } finally {
                                isDragging = false
                                // Cancelled mid-drag: roll the caller's draft back.
                                if (hasStarted && !hasCompleted) onCancelledState.value?.invoke()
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
            try { focusRequester.requestFocus() } catch (error: Throwable) { /* best effort */ }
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
            .heightIn(max = PulseTokens.DialogMaxHeight)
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
    viewModel: AppViewModel,
    title: String,
    options: List<Pair<String, String>>,
    selectedKey: String,
    isAscending: Boolean,
    shouldShowDirectionButtons: Boolean,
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
                    .heightIn(max = PulseTokens.SortDialogListMaxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                for ((key, label) in options) {
                    val isSelected = key == selectedKey
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = PulseTokens.MinTouchTarget)
                            .clip(RoundedCornerShape(PulseTokens.Radius2))
                            .background(if (isSelected) palette.interactive else Color.Transparent)
                            .semantics {
                                role = Role.RadioButton
                                this.selected = isSelected
                            }
                            .pulseClickable { onSelect(key) }
                            .padding(horizontal = PulseTokens.Space3),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = palette.text,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSelected) {
                            Text(
                                if (isAscending) "↑" else "↓",
                                color = palette.accentLight,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Spacer(Modifier.width(PulseTokens.Space2))
                            Icon(Icons.Filled.Check, contentDescription = null, tint = PulseTokens.Accent)
                        }
                    }
                }
            }
            if (shouldShowDirectionButtons && onDirection != null) {
                Spacer(Modifier.height(PulseTokens.Space3))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space2)) {
                    for ((isAscendingOption, label) in listOf(true to viewModel.translate("sortAscending"), false to viewModel.translate("sortDescending"))) {
                        val isSelected = isAscending == isAscendingOption
                        Box(
                            Modifier
                                .weight(1f)
                                .heightIn(min = PulseTokens.MinTouchTarget)
                                .clip(RoundedCornerShape(PulseTokens.Radius2))
                                .background(if (isSelected) palette.interactive else Color.Transparent)
                                .border(
                                    1.dp,
                                    // Neutral segmented look, not an accent chip.
                                    if (isSelected) palette.text else palette.border,
                                    RoundedCornerShape(PulseTokens.Radius2),
                                )
                                .semantics {
                                    role = Role.RadioButton
                                    this.selected = isSelected
                                }
                                .pulseClickable { onDirection(isAscendingOption) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = palette.text,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(PulseTokens.Space4))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PulseTextButton(onClick = { onDismiss() }) { Text(viewModel.translate("close")) }
            }
        }
    }
}

@Composable
fun MenuItem(icon: ImageVector, label: String, isDanger: Boolean = false, onClick: () -> Unit) {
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
            tint = if (isDanger) MaterialTheme.colorScheme.error else palette.textSecondary,
        )
        Spacer(Modifier.width(PulseTokens.Space4))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isDanger) MaterialTheme.colorScheme.error else palette.text,
        )
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    val palette = pulsePalette
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = palette.textSecondary, modifier = Modifier.width(PulseTokens.InfoLabelWidth))
        Text(value, color = palette.text, modifier = Modifier.weight(1f))
    }
}

/** Shared ⋮ track menu; one dialog host, sub-pages switch inside it so the dim never flashes. */
private enum class TrackMenuPage { Menu, PlaylistPicker, Info, DeleteFile }
@Composable
fun TrackMenuHost(
    viewModel: AppViewModel,
    track: Track,
    playlistId: String?,
    onDismiss: () -> Unit,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    var page by remember { mutableStateOf(TrackMenuPage.Menu) }
    var isDeleting by remember { mutableStateOf(false) }
    val liveTrack = tracks.find { it.id == track.id } ?: track
    val deleteConsent by viewModel.deleteConsent.collectAsStateWithLifecycle()
    // Stay up until the system delete-consent dialog replaces this one;
    // closing first flashed the bare list (DECISIONS (ap)).
    LaunchedEffect(isDeleting, deleteConsent, tracks) {
        if (isDeleting && (deleteConsent != null || tracks.none { it.id == track.id })) {
            onDismiss()
        }
    }
    // Direct-delete failure: re-enable the button instead of sticking in deleting state.
    LaunchedEffect(isDeleting) {
        if (isDeleting) {
            kotlinx.coroutines.delay(4_000L)
            isDeleting = false
        }
    }

    AlertDialog(
        onDismissRequest = { haptics.tap(); if (page != TrackMenuPage.Menu) page = TrackMenuPage.Menu else onDismiss() },
        containerColor = palette.elevated,
        shape = RoundedCornerShape(PulseTokens.RadiusDialog),
        title = {
            when (page) {
                TrackMenuPage.PlaylistPicker -> Text(viewModel.translate("playlist"), color = palette.text)
                TrackMenuPage.Info -> Text(viewModel.translate("trackInfo"), color = palette.text)
                TrackMenuPage.DeleteFile -> Text(viewModel.translate("deleteFile"), color = palette.text)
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
                    .heightIn(max = PulseTokens.DialogListMaxHeight)
                    .verticalScroll(rememberScrollState()),
            ) {
                when (page) {
                    TrackMenuPage.PlaylistPicker -> {
                        if (playlists.isEmpty()) {
                            Text(viewModel.translate("playlistsEmptyHint"), color = palette.textSecondary)
                        }
                        for (playlist in playlists) {
                            PulseTextButton(onClick = {
                                viewModel.addToPlaylist(playlist.id, liveTrack)
                                onDismiss()
                                viewModel.showToast(viewModel.translate("songsAdded", 1))
                            }) { Text(playlist.name) }
                        }
                    }
                    TrackMenuPage.Info -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InfoRow(viewModel.translate("sortTitle"), liveTrack.displayTitle)
                        if (liveTrack.artist.isNotBlank()) InfoRow(viewModel.translate("sortArtist"), liveTrack.artist)
                        if (liveTrack.album.isNotBlank()) InfoRow(viewModel.translate("sortAlbum"), liveTrack.album)
                        InfoRow(viewModel.translate("infoDuration"), formatDuration(liveTrack.durationMs))
                        InfoRow(viewModel.translate("infoSize"), "%.1f MB".format(liveTrack.fileSizeBytes / (1024.0 * 1024.0)))
                        if (liveTrack.addedAt > 0) {
                            InfoRow(viewModel.translate("infoAdded"), DateFormat.getDateInstance().format(Date(liveTrack.addedAt)))
                        }
                        InfoRow(viewModel.translate("infoPath"), liveTrack.path)
                    }
                    TrackMenuPage.DeleteFile -> Text(
                        "${liveTrack.displayTitle}\n\n${viewModel.translate("deleteFileConfirm")}",
                        color = palette.textSecondary,
                    )
                    else -> {
                        MenuItem(Icons.Filled.PlayArrow, viewModel.translate("playNext")) {
                            viewModel.playNext(liveTrack); onDismiss(); viewModel.showToast(viewModel.translate("queuedNext"))
                        }
                        MenuItem(Icons.Filled.QueueMusic, viewModel.translate("addToQueue")) {
                            viewModel.addToQueue(liveTrack); onDismiss(); viewModel.showToast(viewModel.translate("queuedAdded"))
                        }
                        MenuItem(Icons.Filled.QueueMusic, viewModel.translate("addToPlaylist")) { page = TrackMenuPage.PlaylistPicker }
                        MenuItem(
                            if (liveTrack.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            if (liveTrack.favorite) viewModel.translate("removeFavorite") else viewModel.translate("addFavorite"),
                        ) {
                            viewModel.toggleFavorite(liveTrack.id); onDismiss()
                        }
                        MenuItem(Icons.Filled.Info, viewModel.translate("trackInfo")) { page = TrackMenuPage.Info }
                        if (playlistId != null) {
                            MenuItem(Icons.Filled.RemoveCircleOutline, viewModel.translate("removeFromPlaylist")) {
                                viewModel.removeFromPlaylist(playlistId, liveTrack.id); onDismiss()
                            }
                        }
                        MenuItem(Icons.Filled.Delete, viewModel.translate("deleteFile"), isDanger = true) { page = TrackMenuPage.DeleteFile }
                        MenuItem(Icons.Filled.Delete, viewModel.translate("removeFromLibrary"), isDanger = true) {
                            viewModel.removeTrackFromLibrary(liveTrack.id); onDismiss(); viewModel.showToast(viewModel.translate("musicDeleted"))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (page == TrackMenuPage.DeleteFile) {
                PulseTextButton(kind = HapticKind.REJECT, enabled = !isDeleting, onClick = {
                    isDeleting = true
                    viewModel.requestDeleteFile(liveTrack)
                }) { Text(viewModel.translate("delete"), color = MaterialTheme.colorScheme.error) }
            } else {
                PulseTextButton(onClick = { onDismiss() }) { Text(viewModel.translate("close")) }
            }
        },
        dismissButton = {
            when {
                page == TrackMenuPage.DeleteFile -> PulseTextButton(onClick = { page = TrackMenuPage.Menu }) { Text(viewModel.translate("cancel")) }
                page != TrackMenuPage.Menu -> PulseTextButton(onClick = { page = TrackMenuPage.Menu }) { Text(viewModel.translate("back")) }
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
            { isNowOn: Boolean -> haptics.toggle(isNowOn); handler(isNowOn) }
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
