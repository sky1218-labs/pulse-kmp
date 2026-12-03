package dev.pulse.kmp.ui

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
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress

/**
 * Bounded LRU artwork cache (docs/DECISIONS.md (d)): decoded bitmaps
 * are capped at [MAX_ARTWORK_PX] on the long edge and the cache evicts
 * by total bytes, so a large library cannot grow it without bound.
 * Coil was evaluated and not adopted: it has no built-in fetcher for
 * embedded artwork, so the extraction code would remain either way.
 */
private const val MAX_ARTWORK_PX = 512
private const val ARTWORK_CACHE_MAX_BYTES = 32 * 1024 * 1024

private class ArtworkLruCache : LinkedHashMap<String, Bitmap?>(64, 0.75f, true) {
    private var bytes = 0

    @Synchronized
    override fun get(key: String): Bitmap? = super.get(key)

    @Synchronized
    fun putBounded(key: String, value: Bitmap?) {
        val old = put(key, value)
        if (old != null) bytes -= old.byteCount
        if (value != null) bytes += value.byteCount
        val it = entries.iterator()
        while (bytes > ARTWORK_CACHE_MAX_BYTES && it.hasNext()) {
            val entry = it.next()
            if (entry.key == key) continue
            entry.value?.let { b -> bytes -= b.byteCount }
            it.remove()
        }
    }

    @Synchronized
    fun contains(key: String): Boolean = containsKey(key)
}

private val artworkCache = ArtworkLruCache()

// ConcurrentHashMap cannot hold null values (put NPEs), so "no ambient
// colour" is tracked in a separate key set instead of a null entry.
private val ambientCache = ConcurrentHashMap<String, Color>()
private val ambientMisses = ConcurrentHashMap.newKeySet<String>()

/** Decode [bytes] downsampled so the long edge is at most [MAX_ARTWORK_PX]. */
private fun decodeArtwork(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= MAX_ARTWORK_PX ||
        bounds.outHeight / (sample * 2) >= MAX_ARTWORK_PX
    ) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

/**
 * Embedded artwork bitmap for [uri], cached per uri (memory only).
 * [uri] is the track's playable URI: a MediaStore content URI is read
 * through the ContentResolver (always permitted with READ_MEDIA_AUDIO),
 * a raw file path falls back to the path-based retriever overload.
 */
suspend fun artworkBitmap(context: android.content.Context, uri: String): Bitmap? {
    if (artworkCache.contains(uri)) return artworkCache.get(uri)
    val bitmap = withContext(Dispatchers.IO) {
        try {
            val retriever = MediaMetadataRetriever()
            try {
                if (uri.startsWith("content://")) {
                    retriever.setDataSource(context, android.net.Uri.parse(uri))
                } else {
                    retriever.setDataSource(uri)
                }
                retriever.embeddedPicture?.let { bytes -> decodeArtwork(bytes) }
            } finally {
                retriever.release()
            }
        } catch (t: Throwable) {
            null
        }
    }
    artworkCache.putBounded(uri, bitmap)
    return bitmap
}

/**
 * Now Playing ambient colour for [path]: average artwork colour run
 * through the shared [dev.pulse.kmp.ui.AmbientColor] darkening
 * (desaturate 30%, darken until white text keeps ≥4.5:1 contrast).
 * Null when there is no artwork or extraction fails — the caller then
 * uses the base elevated→bg gradient, exactly like the design spec.
 */
suspend fun artworkAmbientColor(context: android.content.Context, uri: String): Color? {
    ambientCache[uri]?.let { return it }
    if (uri in ambientMisses) return null
    val color = withContext(Dispatchers.IO) {
        try {
            val bitmap = artworkBitmap(context, uri) ?: return@withContext null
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
            null
        }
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
    val bitmap by produceState<Bitmap?>(initialValue = artworkCache.get(path), path) {
        value = artworkBitmap(context, path)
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

/**
 * Press feedback: scale to [pressedScale] (0.94–0.99 per the design
 * spec) with the fast 150ms ease-out. No square ripple box — pair with
 * `indication = null` on the clickable.
 */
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

/** Three-bar equalizer shown on the currently-playing row. */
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
                    .height((16 * fraction).dp)
                    .background(color, RoundedCornerShape(1.dp)),
            )
        }
    }
}

/**
 * Song row — 64dp tall, 48dp artwork (r8), no divider. The playing row
 * is accent + semibold with equalizer bars (paused current row keeps
 * accent + semibold without the animation).
 */
@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean = false,
    onClick: () -> Unit,
    onMenu: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberPulseHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(PulseTokens.TrackRowHeight)
            .pressScale(interaction, pressedScale = 0.99f)
            .clickable(interactionSource = interaction, indication = null) { haptics.tap(); onClick() }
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
                color = if (isCurrent) PulseTokens.Accent else pulsePalette.text,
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
        IconButton(onClick = { haptics.tap(); onMenu() }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "menu", tint = pulsePalette.textMuted)
        }
    }
}

/**
 * Scroll-wheel number picker (0..[maxValue]) with a centred selection
 * highlight — the Compose equivalent of the Flutter original's
 * ListWheelScrollView pickers (sleep-timer custom time + precise-seek
 * dialog). LazyColumn + snap fling; the centred item is the value.
 */
@Composable
fun WheelPicker(
    value: Int,
    maxValue: Int,
    label: String,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    itemHeight: Dp = 44.dp,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = value.coerceIn(0, maxValue))
    val fling = rememberSnapFlingBehavior(listState)
    LaunchedEffect(listState) {
        var first = true
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                if (index in 0..maxValue) {
                    // Detent feel as the wheel crosses each number
                    // (v1.0.8); the initial emission is not a user
                    // movement, so it stays silent.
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
                        Modifier.fillMaxWidth().height(itemHeight),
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


/* ------------------------------------------------------------------ */
/* v1.0.2 shared UI: one slider, one text field, one sort dialog,      */
/* one track menu — so every screen looks and behaves the same.        */
/* ------------------------------------------------------------------ */

/**
 * The one slider style for the whole app (volume, speed, settings):
 * since v1.0.4 it shares the seek bar's thin-line visuals exactly
 * (docs/DECISIONS.md (r)) — 3dp track growing to 5dp while dragging,
 * 10dp round thumb growing to 16dp with a translucent halo, palette
 * fill/track colours, 48dp touch height. The M3 default slider's
 * chunky track + tall pill thumb read as one long heavy bar and were
 * rejected on device for every slider, not just the seek bar.
 *
 * Contract unchanged from the M3 version: [onValueChange] fires
 * continuously while touching (callers show a local draft, or apply
 * live for volume), [onValueChangeFinished] once on release
 * (commit-on-release, AGENTS.md); a cancelled gesture resets the
 * visuals without committing, matching M3 Slider behaviour.
 */
@Composable
fun PulseSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    PulseThinSlider(
        value = value,
        valueRange = valueRange,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier,
        enabled = enabled,
    )
}

/**
 * Now Playing seek bar (v1.0.3 redesign — docs/DECISIONS.md (q)).
 * Thin wrapper over [PulseThinSlider] so the seek bar and every
 * other slider share one implementation (v1.0.4, (r)).
 */
@Composable
fun PulseSeekBar(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    PulseThinSlider(
        value = value,
        valueRange = valueRange,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier,
        enabled = true,
        contentDescription = contentDescription,
    )
}

/**
 * The shared thin-line slider core behind [PulseSeekBar] and
 * [PulseSlider] (docs/DECISIONS.md (q) + (r)).
 *
 * Apple Music / Spotify language instead of the chunky M3 default:
 * a thin line at rest (3dp) that grows to 5dp while scrubbing, a
 * small round thumb (10dp → 16dp with a translucent halo while
 * dragging), restrained palette contrast (white on dark / accent on
 * light). The touch area stays [PulseTokens.MinTouchTarget] tall —
 * only the visuals are thin.
 *
 * Built on foundation gestures rather than M3 Slider: the value-based
 * M3 Slider is deprecated in 1.5 and the state-based one's
 * thumb/track signatures drift across versions; foundation
 * `awaitEachGesture` is stable, zero-dependency, and keeps the
 * commit-on-release contract (AGENTS.md) exact: [onValueChange]
 * fires for the local draft while touching, [onValueChangeFinished]
 * once on release. Accessibility is provided via semantics
 * (progress range + setProgress for TalkBack adjustment).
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
) {
    val palette = pulsePalette
    // Haptics (v1.0.8): a detent tick when the thumb is grabbed and
    // one when it is released — never a continuous buzz while
    // scrubbing. rememberUpdatedState keeps the gesture lambda on
    // the current instance when the Settings toggle flips.
    val haptics = rememberPulseHaptics()
    val hapticsState = androidx.compose.runtime.rememberUpdatedState(haptics)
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
    val rangeSpan = (valueRange.endInclusive - rangeStart).coerceAtLeast(1f)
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
                        onValueChange(target.coerceIn(valueRange.start, valueRange.endInclusive))
                        onValueChangeFinished?.invoke()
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
                    // Map touch x through the thumb-centre travel range
                    // so the thumb centre tracks the finger exactly.
                    val thumbPx = PulseTokens.SeekThumbSizeActive.toPx()
                    val usable = (size.width - thumbPx).coerceAtLeast(1f)
                    val f = ((x - thumbPx / 2f) / usable).coerceIn(0f, 1f)
                    onValueChange(rangeStart + f * rangeSpan)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    dragging = true
                    hapticsState.value.sliderTick()
                    report(down.position.x)
                    try {
                        var finished = false
                        while (!finished) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            if (change.pressed) {
                                change.consume()
                                report(change.position.x)
                            } else {
                                finished = true
                            }
                        }
                        hapticsState.value.sliderRelease()
                        onValueChangeFinished?.invoke()
                    } finally {
                        // Reset the drag visuals even if the gesture is
                        // cancelled by a parent (matches M3 Slider,
                        // which also skips finished on cancel).
                        dragging = false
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
        // Inactive track (full width, thin, rounded).
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth()
                .height(trackHeight)
                .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                .background(palette.sliderTrack),
        )
        // Played portion, ending at the thumb centre.
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .width(fillWidth)
                .height(trackHeight)
                .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                .background(fillColor),
        )
        // Drag halo (Spotify-style translucent ring around the thumb).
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
        // Thumb.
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

/**
 * The one text-input style (Vercel/Geist neutral language): clear
 * label above, filled neutral container, hairline border, accent
 * only on the focused border + cursor. Used for search fields and
 * dialog inputs so the typing area is obvious at a glance.
 */
@Composable
fun PulseTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    showClear: Boolean = false,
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
                    val haptics = rememberPulseHaptics()
                    IconButton(onClick = { haptics.tap(); onValueChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = "clear", tint = palette.textMuted)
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
            .imePadding()
            .clip(RoundedCornerShape(PulseTokens.RadiusDialog))
            .background(palette.elevated)
            .border(1.dp, palette.border, RoundedCornerShape(PulseTokens.RadiusDialog))
            .padding(PulseTokens.Space5),
    ) { content() }
}

/**
 * The one sort dialog (Home / Playlists / PlaylistDetail). Neutral
 * elevated surface, hairline border, selected row = subtle fill +
 * check (accent only on the check/arrow), 48dp touch rows.
 */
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
    Dialog(onDismissRequest = onDismiss) {
        PulseDialogSurface {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = palette.text,
            )
            Spacer(Modifier.height(PulseTokens.Space3))
            for ((key, label) in options) {
                val selected = key == selectedKey
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = PulseTokens.MinTouchTarget)
                        .clip(RoundedCornerShape(PulseTokens.Radius2))
                        .background(if (selected) palette.interactive else Color.Transparent)
                        .clickable { haptics.tap(); onSelect(key) }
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
                            color = PulseTokens.Accent,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.width(PulseTokens.Space2))
                        Icon(Icons.Filled.Check, contentDescription = null, tint = PulseTokens.Accent)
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
                                    // Neutral selected state (v1.0.8): the
                                    // direction toggle reads as a neutral
                                    // segmented control, not an accent chip.
                                    if (selected) palette.text else palette.border,
                                    RoundedCornerShape(PulseTokens.Radius2),
                                )
                                .clickable { haptics.tap(); onDirection(asc) },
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
                TextButton(onClick = { haptics.tap(); onDismiss() }) { Text(vm.t("close")) }
            }
        }
    }
}

@Composable
fun MenuItem(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = PulseTokens.MinTouchTarget)
            .clickable { haptics.tap(); onClick() }
            .padding(horizontal = PulseTokens.Space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (danger) PulseTokens.Error else palette.textSecondary,
        )
        Spacer(Modifier.width(PulseTokens.Space4))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) PulseTokens.Error else palette.text,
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

/**
 * The one ⋮ track menu, shared by Home, PlaylistDetail and the
 * Player queue (before 1.0.2 the latter two were dead `onMenu={}`).
 * Owns its sub-dialogs (add-to-playlist picker, track info, delete
 * confirmation) so the three call sites cannot drift apart.
 * [playlistId] non-null adds "remove from this playlist" (drops the
 * id only — the file and library entry stay).
 */
@Composable
fun TrackMenuHost(
    vm: AppViewModel,
    track: Track,
    playlistId: String?,
    onDismiss: () -> Unit,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
    val data by vm.data.collectAsStateWithLifecycle()
    var showPickPlaylist by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showDeleteFile by remember { mutableStateOf(false) }
    val liveTrack = data.tracks.find { it.id == track.id } ?: track

    if (!showPickPlaylist && !showInfo && !showDeleteFile) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = palette.elevated,
            shape = RoundedCornerShape(PulseTokens.RadiusDialog),
            title = {
                Text(
                    liveTrack.displayTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = palette.text,
                )
            },
            text = {
                Column {
                    MenuItem(Icons.Filled.PlayArrow, vm.t("playNext")) {
                        vm.playNext(liveTrack); onDismiss(); vm.showToast(vm.t("queuedNext"))
                    }
                    MenuItem(Icons.Filled.QueueMusic, vm.t("addToQueue")) {
                        vm.addToQueue(liveTrack); onDismiss(); vm.showToast(vm.t("queuedAdded"))
                    }
                    MenuItem(Icons.Filled.QueueMusic, vm.t("addToPlaylist")) {
                        showPickPlaylist = true
                    }
                    MenuItem(
                        if (liveTrack.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (liveTrack.favorite) vm.t("removeFavorite") else vm.t("addFavorite"),
                    ) {
                        vm.toggleFavorite(liveTrack.id); onDismiss()
                    }
                    MenuItem(Icons.Filled.Info, vm.t("trackInfo")) { showInfo = true }
                    if (playlistId != null) {
                        MenuItem(Icons.Filled.RemoveCircleOutline, vm.t("removeFromPlaylist")) {
                            vm.removeFromPlaylist(playlistId, liveTrack.id); onDismiss()
                        }
                    }
                    MenuItem(Icons.Filled.Delete, vm.t("deleteFile"), danger = true) {
                        showDeleteFile = true
                    }
                    MenuItem(Icons.Filled.Delete, vm.t("removeFromLibrary"), danger = true) {
                        vm.removeTrackFromLibrary(liveTrack.id); onDismiss(); vm.showToast(vm.t("musicDeleted"))
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(vm.t("close")) } },
        )
    }

    if (showPickPlaylist) {
        AlertDialog(
            onDismissRequest = { showPickPlaylist = false; onDismiss() },
            containerColor = palette.elevated,
            shape = RoundedCornerShape(PulseTokens.RadiusDialog),
            title = { Text(vm.t("playlist"), color = palette.text) },
            text = {
                Column {
                    if (data.playlists.isEmpty()) {
                        Text(vm.t("playlistsEmptyHint"), color = palette.textSecondary)
                    }
                    for (p in data.playlists) {
                        TextButton(onClick = {
                            haptics.tap()
                            vm.addToPlaylist(p.id, liveTrack)
                            showPickPlaylist = false
                            onDismiss()
                            vm.showToast(vm.t("songsAdded", 1))
                        }) { Text(p.name) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPickPlaylist = false; onDismiss() }) { Text(vm.t("close")) }
            },
        )
    }

    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false; onDismiss() },
            containerColor = palette.elevated,
            shape = RoundedCornerShape(PulseTokens.RadiusDialog),
            title = { Text(vm.t("trackInfo"), color = palette.text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            },
            confirmButton = {
                TextButton(onClick = { showInfo = false; onDismiss() }) { Text(vm.t("close")) }
            },
        )
    }

    if (showDeleteFile) {
        AlertDialog(
            onDismissRequest = { showDeleteFile = false; onDismiss() },
            containerColor = palette.elevated,
            shape = RoundedCornerShape(PulseTokens.RadiusDialog),
            title = { Text(vm.t("deleteFile"), color = palette.text) },
            text = {
                Text(
                    "${liveTrack.displayTitle}\n\n${vm.t("deleteFileConfirm")}",
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    haptics.reject()
                    vm.requestDeleteFile(liveTrack)
                    showDeleteFile = false
                    onDismiss()
                }) { Text(vm.t("delete"), color = PulseTokens.Error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteFile = false; onDismiss() }) { Text(vm.t("cancel")) }
            },
        )
    }
}


/**
 * The one switch style. The unchecked state must read clearly on a
 * black background (device report 2026-12-03: dark track + dark
 * thumb were invisible): brighter neutral track, light thumb and a
 * visible border. Checked keeps the accent track + white thumb.
 */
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

/**
 * Speed presets on ONE row, always (device report: 2.0 wrapped to a
 * second line). Compact neutral chips; the row scrolls horizontally
 * on narrow screens instead of wrapping. Custom speeds come from
 * the slider, not from more presets.
 */
@Composable
fun PulseSpeedChips(
    presets: List<Float>,
    selected: Float,
    label: (Float) -> String,
    onSelect: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = pulsePalette
    val haptics = rememberPulseHaptics()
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
                    .clickable { haptics.tap(); onSelect(preset) }
                    .padding(horizontal = PulseTokens.Space4),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(preset),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) PulseTokens.Accent else palette.text,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
