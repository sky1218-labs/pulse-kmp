package dev.pulse.kmp.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.ui.window.Dialog
import dev.pulse.kmp.data.SleepRemaining
import dev.pulse.kmp.data.TimeSeek
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.kmp.playback.PlaybackSnapshot
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Now Playing. Base gradient elevated→bg; above it, the artwork ambient
 * layer (average colour desaturated 30% + darkened to ≥4.5:1 vs white,
 * shared [AmbientColor] logic) fading to transparent at 62% height.
 * Track changes cross-fade ONLY the layer opacity over 550ms — the
 * gradient itself is never animated. While ambient covers the header
 * zone, header chrome goes light (white 0.88), as in the design spec.
 */
@Composable
fun PlayerScreen(vm: AppViewModel, goBack: () -> Unit) {
    val data by vm.data.collectAsStateWithLifecycle()
    // Progress isolation (docs/DECISIONS.md (d)): the parent only
    // observes playing/current/ended, so the 500ms position ticks
    // recompose only the small progress section, not the whole screen.
    val playback by remember {
        vm.snapshot
            .map { Triple(it.playing, it.currentId, it.ended) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = Triple(false, "", false))
    val snapshot = PlaybackSnapshot(playing = playback.first, currentId = playback.second)
    val volume by vm.volume.collectAsStateWithLifecycle()
    val speed by vm.speed.collectAsStateWithLifecycle()
    val sleepDeadline by vm.sleepDeadline.collectAsStateWithLifecycle()
    val sleepEndOfTrack by vm.sleepEndOfTrack.collectAsStateWithLifecycle()
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette

    val selected by vm.selectedTrack.collectAsStateWithLifecycle()
    // The tapped track renders immediately (selectedTrack), even while
    // the playback service is still binding — never a blank page.
    val track = vm.currentTrack ?: selected

    var showSleep by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showTimeJump by remember { mutableStateOf(false) }

    // Ambient colour for the current artwork (null = base gradient only).
    // Deferred past the 280ms screen transition: decoding + averaging on
    // the first frames would recompose mid-animation and jank the slide
    // (docs/DECISIONS.md (j)).
    val context = androidx.compose.ui.platform.LocalContext.current
    val ambient by produceState<Color?>(initialValue = null, track?.playableUri) {
        kotlinx.coroutines.delay(PulseTokens.MotionMediumMs + 60L)
        value = track?.let { artworkAmbientColor(context, it.playableUri) }
    }
    // Playback errors are shown, never silent (docs/DECISIONS.md (i)).
    val playbackError by remember {
        vm.snapshot.map { it.error }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    val headerTint = if (ambient != null) Color.White.copy(alpha = 0.88f) else palette.textSecondary

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.elevated, palette.bg))),
    ) {
        Crossfade(
            targetState = ambient,
            animationSpec = tween(PulseTokens.MotionSlowerMs, easing = PulseTokens.EaseOut),
            label = "ambient",
        ) { color ->
            if (color != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to color,
                                0.62f to Color.Transparent,
                            ),
                        ),
                )
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            // min(72vw, 280dp), r16, paused scale 0.98 (350ms ease-out).
            val artworkDp = minOf(maxWidth * 0.72f, 280.dp)
            val artScale by animateFloatAsState(
                targetValue = if (snapshot.playing) 1f else 0.98f,
                animationSpec = tween(350, easing = PulseTokens.EaseOut),
                label = "artScale",
            )
            Column(Modifier.fillMaxSize().padding(PulseTokens.Space4)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { haptics.tap(); goBack() }) {
                        Icon(Icons.Filled.ExpandMore, contentDescription = vm.t("back"), tint = headerTint)
                    }
                    Spacer(Modifier.weight(1f))
                    val sleepActive = sleepDeadline > 0L || sleepEndOfTrack
                    if (sleepDeadline > 0L) {
                        SleepRemainingText(
                            vm,
                            sleepDeadline,
                            MaterialTheme.typography.labelLarge,
                            PulseTokens.Accent,
                            withPrefix = false,
                        )
                    }
                    IconButton(onClick = { haptics.tap(); showSleep = true }) {
                        Icon(
                            Icons.Filled.Bedtime,
                            contentDescription = vm.t("sleepTimer"),
                            tint = if (sleepActive) PulseTokens.Accent else headerTint,
                        )
                    }
                }

                if (track == null) {
                    // No track chosen yet: still show the full player
                    // chrome (artwork placeholder, title area, disabled
                    // transport) — a bare dash on black reads as a
                    // broken blank screen (device report 2026-12-02).
                    Spacer(Modifier.height(PulseTokens.Space2))
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(artworkDp)
                            .clip(RoundedCornerShape(PulseTokens.Radius3))
                            .background(palette.elevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.MusicNote,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(artworkDp / 2),
                        )
                    }
                    Spacer(Modifier.height(PulseTokens.Space5))
                    Text(
                        vm.t("noTrackSelected"),
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.text,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(PulseTokens.Space4))
                    Row(
                        Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {}, enabled = false, modifier = Modifier.size(PulseTokens.MinTouchTarget)) {
                            Icon(Icons.Filled.SkipPrevious, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(26.dp))
                        }
                        Box(
                            Modifier
                                .size(PulseTokens.PlayButtonSize)
                                .clip(CircleShape)
                                .background(palette.elevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(36.dp))
                        }
                        IconButton(onClick = {}, enabled = false, modifier = Modifier.size(PulseTokens.MinTouchTarget)) {
                            Icon(Icons.Filled.SkipNext, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(26.dp))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    return@Column
                }

                val liveTrack = data.tracks.find { it.id == track.id } ?: track

                Spacer(Modifier.height(PulseTokens.Space2))
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .graphicsLayer {
                            scaleX = artScale
                            scaleY = artScale
                        }
                        .shadow(24.dp, RoundedCornerShape(PulseTokens.Radius3)),
                ) {
                    ArtworkImage(
                        track.playableUri,
                        artworkDp.value.toInt(),
                        cornerRadius = PulseTokens.Radius3,
                    )
                }
                Spacer(Modifier.height(PulseTokens.Space5))
                // Title block with the heart at its right edge (v1.0.5):
                // the old shuffle/repeat/heart/queue icon row is gone —
                // shuffle/repeat moved to Settings, queue view removed;
                // the heart stays where eyes already are: by the title.
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = PulseTokens.MinTouchTarget)) {
                        Text(
                            track.displayTitle,
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.text,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            track.artist.ifBlank { vm.t("unknownArtist") },
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    IconButton(
                        onClick = { haptics.toggle(!liveTrack.favorite); vm.toggleFavorite(track.id) },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(
                            if (liveTrack.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = vm.t("favorites"),
                            tint = if (liveTrack.favorite) PulseTokens.Accent else palette.textSecondary,
                        )
                    }
                }

                if (playbackError != null) {
                    Spacer(Modifier.height(PulseTokens.Space3))
                    Text(
                        "${vm.t("playbackFailed")}: $playbackError",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(PulseTokens.Space4))
                PlayerProgress(vm, fallbackDurationMs = track.durationMs, onJump = { showTimeJump = true })

                // Transport — play/pause is a 72dp circle (play-bg/play-fg),
                // press scale 0.94; skip buttons are 48dp touch targets.
                Row(
                    Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { haptics.tick(); vm.seekBy(-data.settings.skipBackwardSeconds * 1000L) },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.FastRewind, contentDescription = vm.t("skipBackward"), tint = palette.text)
                    }
                    IconButton(
                        onClick = { haptics.tick(); vm.previous() },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.SkipPrevious, contentDescription = null, tint = palette.text, modifier = Modifier.size(26.dp))
                    }
                    val playInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .size(PulseTokens.PlayButtonSize)
                            .clip(CircleShape)
                            .background(palette.playBg)
                            .pressScale(playInteraction, pressedScale = 0.94f)
                            .clickable(
                                interactionSource = playInteraction,
                                indication = null,
                            ) { haptics.tick(); vm.togglePlay() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (snapshot.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = palette.playFg,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    IconButton(
                        onClick = { haptics.tick(); vm.next() },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.SkipNext, contentDescription = null, tint = palette.text, modifier = Modifier.size(26.dp))
                    }
                    IconButton(
                        onClick = { haptics.tick(); vm.seekBy(data.settings.skipForwardSeconds * 1000L) },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.FastForward, contentDescription = vm.t("skipForward"), tint = palette.text)
                    }
                }

                // Speed entry (v1.0.5): a centred pill showing the current
                // rate; tap opens the speed dialog (single-row preset
                // chips + slider, applied immediately and persisted).
                // It used to sit as a row inside the bottom card, below
                // the fold on tall phones — effectively invisible.
                Row(
                    Modifier.fillMaxWidth().padding(top = PulseTokens.Space2),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                            .background(palette.surface)
                            .clickable { haptics.tap(); showSpeed = true }
                            .padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Speed,
                            contentDescription = vm.t("playbackSpeed"),
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(PulseTokens.Space2))
                        Text(
                            "${trimSpeed(speed)}x",
                            style = MaterialTheme.typography.labelLarge.tabular,
                            color = palette.text,
                        )
                    }
                }

                // Bottom controls card — volume / speed rows on one surface.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = PulseTokens.Space4)
                        .clip(RoundedCornerShape(PulseTokens.Radius3))
                        .background(palette.surface)
                        .padding(PulseTokens.Space4),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.VolumeUp, contentDescription = null, tint = palette.textSecondary)
                        PulseSlider(
                            value = volume,
                            onValueChange = { vm.setVolume(it) },
                            valueRange = 0f..1f,
                            modifier = Modifier.weight(1f).padding(horizontal = PulseTokens.Space2),
                        )
                        Text(
                            "${(volume * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge.tabular,
                            color = palette.textSecondary,
                        )
                    }
                }
                if (sleepEndOfTrack) {
                    Text(vm.t("sleepEndOfTrack"), color = PulseTokens.Accent, style = MaterialTheme.typography.labelLarge)
                } else if (sleepDeadline > 0L) {
                    SleepRemainingText(
                        vm,
                        sleepDeadline,
                        MaterialTheme.typography.labelLarge,
                        PulseTokens.Accent,
                    )
                }
            }
        }
    }

    if (showSleep) {
        SleepDialog(vm, onClose = { showSleep = false })
    }
    if (showSpeed) {
        SpeedDialog(vm, speed, onClose = { showSpeed = false })
    }
    if (showTimeJump) {
        TimeJumpDialog(vm, onClose = { showTimeJump = false })
    }
    // Queue list view removed from the player (v1.0.5, user request);
    // the queue itself still drives next/previous and auto-advance.
}

/**
 * Seek bar + time labels. Collects the full playback snapshot itself
 * so 500ms position ticks recompose only this section
 * (docs/DECISIONS.md (d)). Seeks commit on release, per AGENTS.md.
 */
@Composable
private fun PlayerProgress(vm: AppViewModel, fallbackDurationMs: Long, onJump: () -> Unit) {
    val palette = pulsePalette
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = if (snap.durationMs > 0) snap.durationMs else fallbackDurationMs
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    // Inset so the bar sits shorter than the transport row (Apple
    // Music-style, v1.0.3): screen padding Space4 + this Space4.
    Column(Modifier.weight(1f).padding(horizontal = PulseTokens.Space4)) {
        // Drag bubble: the scrub target floats above the bar while
        // dragging (Flutter progress_bar parity, v1.0.2).
        Box(Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
            if (scrub != null) {
                Text(
                    formatDuration(scrub!!.toLong()),
                    style = MaterialTheme.typography.titleMedium.tabular,
                    fontWeight = FontWeight.Bold,
                    color = palette.text,
                    modifier = Modifier
                        .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                        .background(palette.interactive)
                        .border(1.dp, palette.border, RoundedCornerShape(PulseTokens.RadiusPill))
                        .padding(horizontal = PulseTokens.Space3, vertical = PulseTokens.Space1),
                )
            }
        }
        PulseSeekBar(
            value = (scrub ?: snap.positionMs.toFloat()).coerceIn(0f, maxOf(1L, duration).toFloat()),
            valueRange = 0f..maxOf(1L, duration).toFloat(),
            onValueChange = { scrub = it },
            onValueChangeFinished = {
                scrub?.let { vm.seekTo(it.toLong()) }
                scrub = null
            },
            modifier = Modifier.fillMaxWidth(),
            contentDescription = vm.t("seekBar"),
        )
        Row(Modifier.fillMaxWidth()) {
            // Small muted times under the bar ends (Apple Music-style);
            // tabular digits + no wrap so 40-50h times (H:MM:SS) never
            // overflow or jitter while playing.
            Text(
                formatDuration((scrub?.toLong() ?: snap.positionMs)),
                style = MaterialTheme.typography.labelMedium.tabular,
                fontWeight = if (scrub != null) FontWeight.Bold else FontWeight.Medium,
                color = if (scrub != null) palette.text else palette.textMuted,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatDuration(duration),
                style = MaterialTheme.typography.labelMedium.tabular,
                color = palette.textMuted,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
        // Precise seek (Flutter original: timer button right of the
        // progress bar opens the h:m:s wheel dialog).
        val haptics = rememberPulseHaptics()
        IconButton(onClick = { haptics.tap(); onJump() }) {
            Icon(
                Icons.Outlined.Timer,
                contentDescription = vm.t("jumpToTime"),
                tint = palette.textSecondary,
            )
        }
    }
}

private fun trimSpeed(s: Float): String =
    if (s == s.toLong().toFloat()) s.toLong().toString() + ".0" else s.toString()

@Composable
private fun SpeedDialog(vm: AppViewModel, speed: Float, onClose: () -> Unit) {
    val haptics = rememberPulseHaptics()
    var draft by remember { mutableStateOf<Float?>(null) }
    val shown = draft ?: speed
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = pulsePalette.elevated,
        shape = RoundedCornerShape(PulseTokens.RadiusDialog),
        title = { Text(vm.t("playbackSpeed"), color = pulsePalette.text) },
        text = {
            Column {
                Text(
                    "${trimSpeed(shown)}x",
                    style = MaterialTheme.typography.headlineSmall.tabular,
                    color = pulsePalette.text,
                )
                // Slider grab/release and chip taps tick inside the
                // shared components (v1.0.8) — no extra tick here.
                PulseSlider(
                    value = shown,
                    onValueChange = { draft = (Math.round(it * 20) / 20f) },
                    onValueChangeFinished = { draft?.let { vm.setSpeed(it) }; draft = null },
                    valueRange = 0.5f..2f,
                )
                // One row, never wraps (device report 2026-12-03).
                PulseSpeedChips(
                    presets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
                    selected = shown,
                    label = { trimSpeed(it) },
                    onSelect = { vm.setSpeed(it) },
                )
            }
        },
        confirmButton = { TextButton(onClick = { haptics.tap(); onClose() }) { Text(vm.t("close")) } },
    )
}

/**
 * Live sleep-countdown label ("剩餘 14:59" / bare "14:59"). Display
 * only: a 1 s tick inside this leaf composable re-reads the clock so
 * the label counts down, while the timer itself still runs in the
 * playback service/alarm (AGENTS.md — background timing never lives
 * in UI timers) and the rest of the screen never recomposes for it
 * (progress-isolation rule). Renders nothing once expired.
 */
@Composable
private fun SleepRemainingText(
    vm: AppViewModel,
    deadlineMs: Long,
    style: TextStyle,
    color: Color,
    withPrefix: Boolean = true,
) {
    var nowMs by remember(deadlineMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(deadlineMs) {
        while (deadlineMs > 0L) {
            nowMs = System.currentTimeMillis()
            if (nowMs >= deadlineMs) break
            kotlinx.coroutines.delay(1_000L)
        }
    }
    val remaining = SleepRemaining.format(deadlineMs, nowMs) ?: return
    Text(
        if (withPrefix) vm.t("timerRemaining", remaining) else remaining,
        style = style.tabular,
        color = color,
    )
}

/**
 * Sleep timer dialog — layout restored from the Flutter original
 * (lib/presentation/widgets/sleep_timer/sleep_timer_dialog.dart):
 * bedtime header, 3-column preset grid (15/30/45 min, 1/2 h,
 * end-of-track), custom option with h:m:s wheel pickers, and a
 * Stop / Cancel / Start-or-Update action row. Selection applies on
 * Start, not on tap.
 */
@Composable
private fun SleepDialog(vm: AppViewModel, onClose: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val sleepDeadline by vm.sleepDeadline.collectAsStateWithLifecycle()
    val sleepEndOfTrack by vm.sleepEndOfTrack.collectAsStateWithLifecycle()
    val active = sleepDeadline > 0L || sleepEndOfTrack

    // Presets: minutes to label value; -1 = end of track.
    val presets = listOf(15, 30, 45, 60, 120, -1)
    var selectedPreset by remember { mutableStateOf<Int?>(null) }
    var isCustom by remember { mutableStateOf(false) }
    var customH by remember { mutableStateOf(0) }
    var customM by remember { mutableStateOf(30) }
    var customS by remember { mutableStateOf(0) }
    val customMs = TimeSeek.fromHms(customH, customM, customS)
    val canStart = isCustom || selectedPreset != null

    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(PulseTokens.RadiusDialog))
                .background(palette.elevated)
                .padding(PulseTokens.Space5),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(palette.interactive),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Bedtime, contentDescription = null, tint = PulseTokens.Accent, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.height(PulseTokens.Space3))
            Text(vm.t("sleepTimer"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = palette.text)
            Spacer(Modifier.height(PulseTokens.Space1))
            when {
                sleepDeadline > 0L -> SleepRemainingText(
                    vm,
                    sleepDeadline,
                    MaterialTheme.typography.bodySmall,
                    PulseTokens.Accent,
                )
                sleepEndOfTrack -> Text(
                    vm.t("sleepEndOfTrack"),
                    style = MaterialTheme.typography.bodySmall,
                    color = PulseTokens.Accent,
                    textAlign = TextAlign.Center,
                )
                else -> Text(
                    vm.t("sleepTimerSetTime"),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(PulseTokens.Space5))

            // Preset grid, 3 per row.
            for (row in presets.chunked(3)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
                    for (preset in row) {
                        val selected = !isCustom && selectedPreset == preset
                        val (value, unit) = when (preset) {
                            -1 -> "" to vm.t("sleepEndOfTrack")
                            60 -> "1" to vm.t("hourLabel")
                            120 -> "2" to vm.t("hourLabel")
                            else -> preset.toString() to vm.t("minuteLabel")
                        }
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(PulseTokens.Radius2))
                                .background(if (selected) palette.elevated else palette.interactive)
                                .border(
                                    1.dp,
                                    if (selected) PulseTokens.Accent else palette.border,
                                    RoundedCornerShape(PulseTokens.Radius2),
                                )
                                .clickable { haptics.tick(); selectedPreset = preset; isCustom = false }
                                .padding(vertical = PulseTokens.Space3),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (preset == -1) {
                                Icon(
                                    Icons.Filled.MusicNote,
                                    contentDescription = null,
                                    tint = if (selected) PulseTokens.Accent else palette.text,
                                )
                            } else {
                                Text(
                                    value,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) PulseTokens.Accent else palette.text,
                                )
                            }
                            Text(
                                unit,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) PulseTokens.Accent else palette.textSecondary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(PulseTokens.Space3))
            }

            // Custom option.
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(PulseTokens.Radius2))
                    .background(if (isCustom) PulseTokens.Accent.copy(alpha = 0.12f) else Color.Transparent)
                    .clickable { haptics.tick(); isCustom = true; selectedPreset = null }
                    .padding(vertical = PulseTokens.Space3),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Speed,
                    contentDescription = null,
                    tint = if (isCustom) PulseTokens.Accent else palette.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.size(PulseTokens.Space2))
                Text(
                    if (isCustom) TimeSeek.format(customMs) else vm.t("customTime"),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCustom) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isCustom) PulseTokens.Accent else palette.textSecondary,
                )
            }
            if (isCustom) {
                Spacer(Modifier.height(PulseTokens.Space3))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PulseTokens.Radius2))
                        .background(palette.bg)
                        .padding(PulseTokens.Space3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WheelPicker(customH, 23, vm.t("hourLabel"), { customH = it }, Modifier.weight(1f), itemHeight = 36.dp)
                    Text(":", style = MaterialTheme.typography.titleLarge, color = palette.textMuted)
                    WheelPicker(customM, 59, vm.t("minuteLabel"), { customM = it }, Modifier.weight(1f), itemHeight = 36.dp)
                    Text(":", style = MaterialTheme.typography.titleLarge, color = palette.textMuted)
                    WheelPicker(customS, 59, vm.t("secondLabel"), { customS = it }, Modifier.weight(1f), itemHeight = 36.dp)
                }
            }
            Spacer(Modifier.height(PulseTokens.Space5))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
                if (active) {
                    Button(
                        onClick = { haptics.tick(); vm.stopSleep(); onClose() },
                        modifier = Modifier.weight(1f),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text(vm.t("stopTimer")) }
                }
                TextButton(onClick = { haptics.tap(); onClose() }, modifier = Modifier.weight(1f)) { Text(vm.t("cancel")) }
                Button(
                    onClick = {
                        haptics.confirm()
                        when {
                            isCustom -> if (customMs > 0) vm.startSleepTimed(customMs) else vm.startSleepEndOfTrack()
                            selectedPreset == -1 -> vm.startSleepEndOfTrack()
                            selectedPreset != null -> vm.startSleepTimed(selectedPreset!! * 60_000L)
                        }
                        onClose()
                    },
                    enabled = canStart,
                    modifier = Modifier.weight(1f),
                ) { Text(if (active) vm.t("update") else vm.t("start")) }
            }
        }
    }
}

/**
 * Precise-seek dialog — layout restored from the Flutter original
 * (lib/presentation/widgets/player/time_input_dialog.dart): title,
 * total duration, h:m:s wheel pickers initialised at the current
 * position, selected-time preview (red + message when it exceeds the
 * duration), Cancel / Jump. Jump clamps into the track as a backstop.
 */
@Composable
private fun TimeJumpDialog(vm: AppViewModel, onClose: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val durationMs = snap.durationMs
    val initial = remember { TimeSeek.toHms(snap.positionMs) }
    var hours by remember { mutableStateOf(initial.first) }
    var minutes by remember { mutableStateOf(initial.second) }
    var seconds by remember { mutableStateOf(initial.third) }
    val selectedMs = TimeSeek.fromHms(hours, minutes, seconds)
    val valid = TimeSeek.isValid(selectedMs, durationMs)
    val maxHours = (durationMs / 3_600_000L).toInt().coerceAtLeast(0)

    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(PulseTokens.RadiusDialog))
                .background(palette.elevated)
                .padding(PulseTokens.Space5),
        ) {
            Text(vm.t("jumpToTime"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = palette.text)
            Spacer(Modifier.height(PulseTokens.Space1))
            Text(
                vm.t("totalDuration", TimeSeek.format(durationMs)),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(PulseTokens.Space4))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                WheelPicker(hours, maxHours, vm.t("hourLabel"), { hours = it }, Modifier.weight(1f))
                Text(":", style = MaterialTheme.typography.headlineSmall, color = palette.textMuted)
                WheelPicker(minutes, 59, vm.t("minuteLabel"), { minutes = it }, Modifier.weight(1f))
                Text(":", style = MaterialTheme.typography.headlineSmall, color = palette.textMuted)
                WheelPicker(seconds, 59, vm.t("secondLabel"), { seconds = it }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(PulseTokens.Space3))
            Text(
                TimeSeek.format(selectedMs),
                style = MaterialTheme.typography.headlineMedium.tabular,
                color = if (valid) palette.text else MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!valid) {
                Spacer(Modifier.height(PulseTokens.Space2))
                Text(
                    vm.t("timeExceedsDuration"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(PulseTokens.Space5))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { haptics.tap(); onClose() }) { Text(vm.t("cancel")) }
                Spacer(Modifier.size(PulseTokens.Space3))
                Button(
                    onClick = {
                        haptics.confirm()
                        vm.seekTo(TimeSeek.clamp(selectedMs, durationMs))
                        onClose()
                    },
                    enabled = valid,
                ) { Text(vm.t("jump")) }
            }
        }
    }
}
