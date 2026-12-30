package dev.pulse.kmp.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.kmp.playback.PlaybackSnapshot
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Now Playing. Ambient layer fades to transparent at 62%; track changes cross-fade layer opacity only — never animate the gradient. */
@Composable
fun PlayerScreen(vm: AppViewModel, goBack: () -> Unit) {
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    // Progress isolation (docs/DECISIONS.md (d)): observe only
    // playing/current/ended so position ticks don't recompose the screen.
    val playback by remember {
        vm.snapshot
            .map { Triple(it.playWhenReady, it.currentId, it.ended) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = Triple(false, "", false))
    val snapshot = PlaybackSnapshot(
        playing = playback.first,
        playWhenReady = playback.first,
        currentId = playback.second,
    )
    val isPlayingNow by vm.isPlayingNow.collectAsStateWithLifecycle()
    val volume by vm.volume.collectAsStateWithLifecycle()
    val speed by vm.speed.collectAsStateWithLifecycle()
    val sleepDeadline by vm.sleepDeadline.collectAsStateWithLifecycle()
    val sleepEndOfTrack by vm.sleepEndOfTrack.collectAsStateWithLifecycle()
    val palette = pulsePalette

    val selected by vm.selectedTrack.collectAsStateWithLifecycle()
    // Render tapped track immediately while service binds — never blank.
    val track = vm.currentTrack ?: selected

    var showSleep by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showTimeJump by remember { mutableStateOf(false) }

    // Ambient deferred past the transition — decoding early janks the slide (docs/DECISIONS.md (j)).
    val context = androidx.compose.ui.platform.LocalContext.current
    // Keep the previous track's colour until the new one is ready, so the
    // ambient layer never flashes back to transparent on a track change.
    var ambient by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(track?.playableUri) {
        kotlinx.coroutines.delay(PulseTokens.MotionMediumMs + 60L)
        ambient = track?.let { artworkAmbientColor(context, it.playableUri) }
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
            val artworkDp = minOf(maxWidth * 0.72f, 280.dp, maxHeight * 0.36f)
            val artScale by animateFloatAsState(
                targetValue = if (isPlayingNow) 1f else 0.98f,
                animationSpec = tween(350, easing = PulseTokens.EaseOut),
                label = "artScale",
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(PulseTokens.Space4),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PulseIconButton(onClick = { goBack() }) {
                        Icon(Icons.Filled.ExpandMore, contentDescription = vm.t("back"), tint = headerTint)
                    }
                    Spacer(Modifier.weight(1f))
                    val sleepActive = sleepDeadline > 0L || sleepEndOfTrack
                    if (sleepDeadline > 0L) {
                        SleepRemainingText(
                            vm,
                            sleepDeadline,
                            MaterialTheme.typography.labelLarge,
                            palette.accentLight,
                        )
                    } else if (sleepEndOfTrack) {
                        Text(
                            vm.t("sleepEndOfTrack"),
                            color = palette.accentLight,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    PulseIconButton(onClick = { showSleep = true }) {
                        Icon(
                            Icons.Filled.Bedtime,
                            contentDescription = vm.t("sleepTimer"),
                            tint = if (sleepActive) PulseTokens.Accent else headerTint,
                        )
                    }
                }

                if (track == null) {
                    // Show full chrome even with no track — bare dash reads as broken.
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
                        PulseIconButton(onClick = {}, enabled = false, modifier = Modifier.size(PulseTokens.MinTouchTarget)) {
                            Icon(Icons.Filled.SkipPrevious, contentDescription = vm.t("previous"), tint = palette.textMuted, modifier = Modifier.size(26.dp))
                        }
                        Box(
                            Modifier
                                .size(PulseTokens.PlayButtonSize)
                                .clip(CircleShape)
                                .background(palette.elevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = vm.t("play"), tint = palette.textMuted, modifier = Modifier.size(36.dp))
                        }
                        PulseIconButton(onClick = {}, enabled = false, modifier = Modifier.size(PulseTokens.MinTouchTarget)) {
                            Icon(Icons.Filled.SkipNext, contentDescription = vm.t("next"), tint = palette.textMuted, modifier = Modifier.size(26.dp))
                        }
                    }
                    Spacer(Modifier.height(PulseTokens.Space5))
                    return@Column
                }

                val liveTrack = tracks.find { it.id == track.id } ?: track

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
                // Long titles marquee on one line; tapping expands to the
                // full wrapped title/artist (reset per track) so the whole
                // name is readable without waiting for the scroll
                // (docs/DECISIONS.md (ag)). The clickable area stays inside
                // the horizontal padding, clear of the favourite button.
                var titleExpanded by remember(track.id) { mutableStateOf(false) }
                Box(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PulseTokens.MinTouchTarget)
                            .pulseClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { titleExpanded = !titleExpanded },
                    ) {
                        if (titleExpanded) {
                            Text(
                                track.displayTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = palette.text,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                track.artist.ifBlank { vm.t("unknownArtist") },
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            MarqueeText(
                                track.displayTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = palette.text,
                                modifier = Modifier.fillMaxWidth(),
                                centered = true,
                            )
                            MarqueeText(
                                track.artist.ifBlank { vm.t("unknownArtist") },
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textSecondary,
                                modifier = Modifier.fillMaxWidth(),
                                centered = true,
                            )
                        }
                    }
                    PulseIconButton(
                        kind = HapticPolicy.toggleKind(!liveTrack.favorite),
                        onClick = { vm.toggleFavorite(track.id) },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(
                            if (liveTrack.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = vm.t(if (liveTrack.favorite) "removeFavorite" else "addFavorite"),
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

                Row(
                    Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PulseIconButton(
                        onClick = { vm.seekBy(-settings.skipBackwardSeconds * 1000L) },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.FastRewind, contentDescription = vm.t("skipBackward"), tint = palette.text)
                    }
                    PulseIconButton(
                        onClick = { vm.previous() },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.SkipPrevious, contentDescription = vm.t("previous"), tint = palette.text, modifier = Modifier.size(26.dp))
                    }
                    val playInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .size(PulseTokens.PlayButtonSize)
                            .clip(CircleShape)
                            .background(palette.playBg)
                            .pressScale(playInteraction, pressedScale = 0.94f)
                            .pulseClickable(
                                interactionSource = playInteraction,
                                indication = null,
                            ) { vm.togglePlay() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (snapshot.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = vm.t(if (snapshot.playing) "pause" else "play"),
                            tint = palette.playFg,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    PulseIconButton(
                        onClick = { vm.next() },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.SkipNext, contentDescription = vm.t("next"), tint = palette.text, modifier = Modifier.size(26.dp))
                    }
                    PulseIconButton(
                        onClick = { vm.seekBy(settings.skipForwardSeconds * 1000L) },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.FastForward, contentDescription = vm.t("skipForward"), tint = palette.text)
                    }
                }

                Row(
                    Modifier.fillMaxWidth().padding(top = PulseTokens.Space2),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Row(
                        Modifier
                            .heightIn(min = PulseTokens.MinTouchTarget)
                            .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                            .background(palette.surface)
                            .pulseClickable { showSpeed = true }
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
                            onValueChangeFinished = { vm.commitVolume() },
                            // Cancelled drag rolls back to the committed volume.
                            onValueChangeCancelled = { vm.setVolume(settings.defaultVolume) },
                            valueRange = 0f..1f,
                            contentDescription = vm.t("volume"),
                            modifier = Modifier.weight(1f).padding(horizontal = PulseTokens.Space2),
                        )
                        Text(
                            "${(volume * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge.tabular,
                            color = palette.textSecondary,
                            textAlign = TextAlign.End,
                            // Fixed width: the slider must not jitter
                            // as the percent gains/loses a digit.
                            modifier = Modifier.width(44.dp),
                        )
                    }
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
}

/** Seek bar + labels; collects snapshot itself so ticks recompose only here (docs/DECISIONS.md (d)). Seeks commit on release. */
@Composable
private fun PlayerProgress(vm: AppViewModel, fallbackDurationMs: Long, onJump: () -> Unit) {
    val palette = pulsePalette
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val scrubState = remember { mutableStateOf<Float?>(null) }
    var scrub by scrubState
    val scrubbingState = remember { mutableStateOf(false) }
    var scrubbing by scrubbingState
    val scope = rememberCoroutineScope()
    val duration = if (snap.durationMs > 0) snap.durationMs else fallbackDurationMs
    LaunchedEffect(snap.positionMs, scrub, scrubbing) {
        // Only auto-clear after release: while the finger is down the
        // playing position passing near the target must not yank the thumb.
        val target = scrub
        if (!scrubbing && target != null && kotlin.math.abs(snap.positionMs - target.toLong()) < 2_000L) {
            scrub = null
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(horizontal = PulseTokens.Space4)) {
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
            onValueChange = { scrubbing = true; scrub = it },
            onValueChangeFinished = {
                scrubbing = false
                // Keep showing the target until playback reports near it,
                // otherwise the thumb bounces back to the old position.
                val target = scrubState.value
                if (target != null) {
                    vm.seekTo(target.toLong())
                    scope.launch {
                        kotlinx.coroutines.delay(1_500L)
                        if (!scrubbingState.value && scrub == target) scrub = null
                    }
                }
            },
            onValueChangeCancelled = { scrubbing = false; scrub = null },
            modifier = Modifier.fillMaxWidth(),
            contentDescription = vm.t("seekBar"),
        )
        Row(Modifier.fillMaxWidth()) {
            // Tabular + no-wrap so 40–50h times never overflow/jitter.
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
        PulseIconButton(onClick = { onJump() }) {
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
    val draftState = remember { mutableStateOf<Float?>(null) }
    var draft by draftState
    var draftCommitted by remember { mutableStateOf(false) }
    LaunchedEffect(speed, draft, draftCommitted) {
        val pending = draft
        if (pending != null) {
            if (pending == speed) {
                draft = null; draftCommitted = false
            } else if (draftCommitted) {
                // If the committed value never flows back (e.g. clamped
                // elsewhere), don't leave a stuck draft masking reality.
                kotlinx.coroutines.delay(600L)
                if (draftState.value == pending) draft = null
            }
        }
    }
    val speedState = androidx.compose.runtime.rememberUpdatedState(speed)
    val shown = draft ?: speed
    AlertDialog(
        onDismissRequest = { haptics.tap(); onClose() },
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
                // Ticks happen inside shared components — none here.
                PulseSlider(
                    value = shown,
                    onValueChange = { draftCommitted = false; draft = (Math.round(it * 20) / 20f) },
                    onValueChangeFinished = {
                        val committed = draftState.value
                        if (committed != null && committed != speedState.value) {
                            draftCommitted = true
                            vm.setSpeed(committed)
                            vm.commitSpeed()
                        } else {
                            draft = null; draftCommitted = false
                        }
                    },
                    onValueChangeCancelled = { draft = null; draftCommitted = false },
                    valueRange = 0.5f..2f,
                    contentDescription = vm.t("playbackSpeed"),
                )
                PulseSpeedChips(
                    presets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
                    selected = shown,
                    label = { trimSpeed(it) },
                    onSelect = { draft = null; draftCommitted = false; vm.setSpeed(it); vm.commitSpeed() },
                )
            }
        },
        confirmButton = { PulseTextButton(onClick = { onClose() }) { Text(vm.t("close")) } },
    )
}

/** Sleep countdown label, display only — timer runs in the service (AGENTS.md); 1s tick stays in this leaf. */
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

/** Sleep timer dialog. Selection applies on Start, not on tap. */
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
    val canStart = if (isCustom) customMs > 0L else selectedPreset != null

    Dialog(onDismissRequest = { haptics.tap(); onClose() }) {
        // Scrollable surface: custom-time wheels must not push the
        // buttons off a short/landscape screen.
        PulseDialogSurface {
        Column(
            Modifier.fillMaxWidth(),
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
                    palette.accentLight,
                )
                sleepEndOfTrack -> Text(
                    vm.t("sleepEndOfTrack"),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentLight,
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
                                .pulseClickable { selectedPreset = preset; isCustom = false }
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
                                    color = if (selected) palette.accentLight else palette.text,
                                )
                            }
                            Text(
                                unit,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) palette.accentLight else palette.textSecondary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(PulseTokens.Space3))
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(PulseTokens.Radius2))
                    .background(if (isCustom) PulseTokens.Accent.copy(alpha = 0.12f) else Color.Transparent)
                    .pulseClickable { isCustom = true; selectedPreset = null }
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
                    color = if (isCustom) palette.accentLight else palette.textSecondary,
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
                    WheelPicker(customH, 23, vm.t("hourLabel"), { customH = it }, Modifier.weight(1f))
                    Text(":", style = MaterialTheme.typography.titleLarge, color = palette.textMuted)
                    WheelPicker(customM, 59, vm.t("minuteLabel"), { customM = it }, Modifier.weight(1f))
                    Text(":", style = MaterialTheme.typography.titleLarge, color = palette.textMuted)
                    WheelPicker(customS, 59, vm.t("secondLabel"), { customS = it }, Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(PulseTokens.Space5))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
                if (active) {
                    PulseButton(
                        onClick = { vm.stopSleep(); onClose() },
                        modifier = Modifier.weight(1f),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text(vm.t("stopTimer")) }
                }
                PulseTextButton(onClick = { onClose() }, modifier = Modifier.weight(1f)) { Text(vm.t("cancel")) }
                PulseButton(
                    kind = HapticKind.CONFIRM,
                    onClick = {
                        when {
                            isCustom -> vm.startSleepTimed(customMs)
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
}

/** Precise-seek dialog (h:m:s wheels). Jump clamps into the track. */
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

    Dialog(onDismissRequest = { haptics.tap(); onClose() }) {
        PulseDialogSurface {
        Column(Modifier.fillMaxWidth()) {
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
                PulseTextButton(onClick = { onClose() }) { Text(vm.t("cancel")) }
                Spacer(Modifier.size(PulseTokens.Space3))
                PulseButton(
                    kind = HapticKind.CONFIRM,
                    onClick = {
                        vm.seekTo(TimeSeek.clamp(selectedMs, durationMs))
                        onClose()
                    },
                    enabled = valid,
                ) { Text(vm.t("jump")) }
            }
        }
        }
    }
}
