package dev.pulse.kmp.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.kmp.data.SleepRemaining
import dev.pulse.kmp.data.TimeSeek
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Now Playing. Track changes cross-fade ambient opacity only — never animate the gradient. */
@Composable
fun PlayerScreen(viewModel: AppViewModel, onNavigateBack: () -> Unit) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // Progress isolation (docs/DECISIONS.md (d)): position ticks must not recompose this screen.
    // The play button follows intent, not audible output, so buffering
    // still shows pause; isPlayingNow drives the artwork animation.
    val initialSnapshot = remember { viewModel.snapshot.value }
    val hasPlayIntent by remember {
        viewModel.snapshot
            .map { it.playWhenReady }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialSnapshot.playWhenReady)
    val isPlayingNow by viewModel.isPlayingNow.collectAsStateWithLifecycle()
    val volume by viewModel.volume.collectAsStateWithLifecycle()
    val speed by viewModel.speed.collectAsStateWithLifecycle()
    val sleepDeadline by viewModel.sleepDeadline.collectAsStateWithLifecycle()
    val sleepEndOfTrack by viewModel.sleepEndOfTrack.collectAsStateWithLifecycle()
    val palette = pulsePalette

    val selected by viewModel.selectedTrack.collectAsStateWithLifecycle()
    // Render tapped track immediately while service binds — never blank.
    val track = viewModel.currentTrack ?: selected

    var isSleepDialogVisible by remember { mutableStateOf(false) }
    var isSpeedDialogVisible by remember { mutableStateOf(false) }
    var isTimeJumpDialogVisible by remember { mutableStateOf(false) }

    // Ambient decode waits out the transition or it janks the slide (docs/DECISIONS.md (j));
    // the previous colour stays until the new one is ready, so it never flashes transparent.
    val context = LocalContext.current
    var ambientColor by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(track?.playableUri) {
        delay(PulseTokens.MotionMediumMs + AMBIENT_EXTRA_DELAY_MS)
        ambientColor = track?.let { artworkAmbientColor(context, it.playableUri) }
    }
    // Playback errors are shown, never silent (docs/DECISIONS.md (i)).
    val playbackError by remember {
        viewModel.snapshot.map { it.error }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialSnapshot.error)
    val headerTint = if (ambientColor != null) Color.White.copy(alpha = 0.88f) else palette.textSecondary

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.elevated, palette.bg))),
    ) {
        Crossfade(
            targetState = ambientColor,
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
            val artworkSizeDp = minOf(maxWidth * 0.72f, 280.dp, maxHeight * 0.36f)
            val artworkScale by animateFloatAsState(
                targetValue = if (isPlayingNow) 1f else 0.98f,
                animationSpec = tween(350, easing = PulseTokens.EaseOut),
                label = "artworkScale",
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(PulseTokens.Space4),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PulseIconButton(onClick = { onNavigateBack() }) {
                        Icon(Icons.Filled.ExpandMore, contentDescription = viewModel.translate("back"), tint = headerTint)
                    }
                    Spacer(Modifier.weight(1f))
                    val isSleepTimerActive = sleepDeadline > 0L || sleepEndOfTrack
                    if (sleepDeadline > 0L) {
                        SleepRemainingText(
                            viewModel,
                            sleepDeadline,
                            MaterialTheme.typography.labelLarge,
                            palette.accentLight,
                        )
                    } else if (sleepEndOfTrack) {
                        Text(
                            viewModel.translate("sleepEndOfTrack"),
                            color = palette.accentLight,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    PulseIconButton(onClick = { isSleepDialogVisible = true }) {
                        Icon(
                            Icons.Filled.Bedtime,
                            contentDescription = viewModel.translate("sleepTimer"),
                            tint = if (isSleepTimerActive) PulseTokens.Accent else headerTint,
                        )
                    }
                }

                if (track == null) {
                    // Full chrome even with no track; a bare dash reads as broken.
                    Spacer(Modifier.height(PulseTokens.Space2))
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(artworkSizeDp)
                            .clip(RoundedCornerShape(PulseTokens.Radius3))
                            .background(palette.elevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.MusicNote,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(artworkSizeDp / 2),
                        )
                    }
                    Spacer(Modifier.height(PulseTokens.Space5))
                    Text(
                        viewModel.translate("noTrackSelected"),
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
                        DisabledTransportButton(Icons.Filled.SkipPrevious, viewModel.translate("previous"), palette.textMuted)
                        Box(
                            Modifier
                                .size(PulseTokens.PlayButtonSize)
                                .clip(CircleShape)
                                .background(palette.elevated),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = viewModel.translate("play"), tint = palette.textMuted, modifier = Modifier.size(36.dp))
                        }
                        DisabledTransportButton(Icons.Filled.SkipNext, viewModel.translate("next"), palette.textMuted)
                    }
                    Spacer(Modifier.height(PulseTokens.Space5))
                    return@Column
                }

                val libraryTrack = tracks.find { it.id == track.id } ?: track

                Spacer(Modifier.height(PulseTokens.Space2))
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .graphicsLayer {
                            scaleX = artworkScale
                            scaleY = artworkScale
                        }
                        .shadow(24.dp, RoundedCornerShape(PulseTokens.Radius3)),
                ) {
                    ArtworkImage(
                        track.playableUri,
                        artworkSizeDp.value.toInt(),
                        cornerRadius = PulseTokens.Radius3,
                    )
                }
                Spacer(Modifier.height(PulseTokens.Space5))
                // Long titles marquee; tapping expands the full title/artist,
                // reset per track (docs/DECISIONS.md (ag)).
                var isTitleExpanded by remember(track.id) { mutableStateOf(false) }
                Box(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PulseTokens.MinTouchTarget)
                            .pulseClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { isTitleExpanded = !isTitleExpanded },
                    ) {
                        if (isTitleExpanded) {
                            Text(
                                track.displayTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = palette.text,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                track.artist.ifBlank { viewModel.translate("unknownArtist") },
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
                                isCentered = true,
                            )
                            MarqueeText(
                                track.artist.ifBlank { viewModel.translate("unknownArtist") },
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textSecondary,
                                modifier = Modifier.fillMaxWidth(),
                                isCentered = true,
                            )
                        }
                    }
                    PulseIconButton(
                        kind = HapticPolicy.kindForToggleState(!libraryTrack.favorite),
                        onClick = { viewModel.toggleFavorite(track.id) },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(PulseTokens.MinTouchTarget)
                            .testTag("player_favorite"),
                    ) {
                        Icon(
                            if (libraryTrack.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = viewModel.translate(if (libraryTrack.favorite) "removeFavorite" else "addFavorite"),
                            tint = if (libraryTrack.favorite) PulseTokens.Accent else palette.textSecondary,
                        )
                    }
                }

                if (playbackError != null) {
                    Spacer(Modifier.height(PulseTokens.Space3))
                    Text(
                        "${viewModel.translate("playbackFailed")}: $playbackError",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(PulseTokens.Space4))
                PlayerProgress(viewModel, fallbackDurationMs = track.durationMs, onJump = { isTimeJumpDialogVisible = true })

                Row(
                    Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PulseIconButton(
                        onClick = { viewModel.seekBy(-settings.skipBackwardSeconds * 1000L) },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.FastRewind, contentDescription = viewModel.translate("skipBackward"), tint = palette.text)
                    }
                    PulseIconButton(
                        onClick = { viewModel.previous() },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget).testTag("player_previous"),
                    ) {
                        Icon(Icons.Filled.SkipPrevious, contentDescription = viewModel.translate("previous"), tint = palette.text, modifier = Modifier.size(26.dp))
                    }
                    val playInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .testTag("player_play_pause")
                            .size(PulseTokens.PlayButtonSize)
                            .clip(CircleShape)
                            .background(palette.playBg)
                            .pressScale(playInteraction, pressedScale = 0.94f)
                            .pulseClickable(
                                interactionSource = playInteraction,
                                indication = null,
                            ) { viewModel.togglePlay() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (hasPlayIntent) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = viewModel.translate(if (hasPlayIntent) "pause" else "play"),
                            tint = palette.playFg,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    PulseIconButton(
                        onClick = { viewModel.next() },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget).testTag("player_next"),
                    ) {
                        Icon(Icons.Filled.SkipNext, contentDescription = viewModel.translate("next"), tint = palette.text, modifier = Modifier.size(26.dp))
                    }
                    PulseIconButton(
                        onClick = { viewModel.seekBy(settings.skipForwardSeconds * 1000L) },
                        modifier = Modifier.size(PulseTokens.MinTouchTarget),
                    ) {
                        Icon(Icons.Filled.FastForward, contentDescription = viewModel.translate("skipForward"), tint = palette.text)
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
                            .pulseClickable { isSpeedDialogVisible = true }
                            .padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Speed,
                            contentDescription = viewModel.translate("playbackSpeed"),
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(PulseTokens.Space2))
                        Text(
                            "${formatSpeedLabel(speed)}x",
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
                            onValueChange = { viewModel.setVolume(it) },
                            onValueChangeFinished = { viewModel.commitVolume() },
                            onValueChangeCancelled = { viewModel.setVolume(settings.defaultVolume) },
                            valueRange = 0f..1f,
                            contentDescription = viewModel.translate("volume"),
                            modifier = Modifier.weight(1f).padding(horizontal = PulseTokens.Space2),
                        )
                        Text(
                            "${(volume * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge.tabular,
                            color = palette.textSecondary,
                            textAlign = TextAlign.End,
                            // Fixed width so the slider does not jitter per digit.
                            modifier = Modifier.width(44.dp),
                        )
                    }
                }
            }
        }
    }

    if (isSleepDialogVisible) {
        SleepDialog(viewModel, onClose = { isSleepDialogVisible = false })
    }
    if (isSpeedDialogVisible) {
        SpeedDialog(viewModel, speed, onClose = { isSpeedDialogVisible = false })
    }
    if (isTimeJumpDialogVisible) {
        TimeJumpDialog(viewModel, onClose = { isTimeJumpDialogVisible = false })
    }
}

/** Seek bar leaf: ticks recompose only here (docs/DECISIONS.md (d)); seeks commit on release. */
@Composable
private fun PlayerProgress(viewModel: AppViewModel, fallbackDurationMs: Long, onJump: () -> Unit) {
    val palette = pulsePalette
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val scrubPositionState = remember { mutableStateOf<Float?>(null) }
    var scrubPositionMs by scrubPositionState
    val isScrubbingState = remember { mutableStateOf(false) }
    var isScrubbing by isScrubbingState
    val scope = rememberCoroutineScope()
    val durationMs = if (snapshot.durationMs > 0) snapshot.durationMs else fallbackDurationMs
    LaunchedEffect(snapshot.positionMs, scrubPositionMs, isScrubbing) {
        // Auto-clear only after release, or playback passing the target yanks the thumb.
        val targetMs = scrubPositionMs
        if (!isScrubbing && targetMs != null &&
            kotlin.math.abs(snapshot.positionMs - targetMs.toLong()) < SCRUB_SETTLE_TOLERANCE_MS
        ) {
            scrubPositionMs = null
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(horizontal = PulseTokens.Space4)) {
        Box(Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
            if (scrubPositionMs != null) {
                Text(
                    formatDuration(scrubPositionMs!!.toLong()),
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
            value = (scrubPositionMs ?: snapshot.positionMs.toFloat()).coerceIn(0f, maxOf(1L, durationMs).toFloat()),
            valueRange = 0f..maxOf(1L, durationMs).toFloat(),
            onValueChange = { isScrubbing = true; scrubPositionMs = it },
            onValueChangeFinished = {
                isScrubbing = false
                // Keep showing the target until playback nears it, or the thumb bounces back.
                val targetMs = scrubPositionState.value
                if (targetMs != null) {
                    viewModel.seekTo(targetMs.toLong())
                    scope.launch {
                        delay(SCRUB_TARGET_HOLD_MS)
                        if (!isScrubbingState.value && scrubPositionMs == targetMs) scrubPositionMs = null
                    }
                }
            },
            onValueChangeCancelled = { isScrubbing = false; scrubPositionMs = null },
            modifier = Modifier.fillMaxWidth(),
            contentDescription = viewModel.translate("seekBar"),
        )
        Row(Modifier.fillMaxWidth()) {
            // Tabular, no-wrap: 40-50h times must not overflow or jitter.
            Text(
                formatDuration(scrubPositionMs?.toLong() ?: snapshot.positionMs),
                style = MaterialTheme.typography.labelMedium.tabular,
                fontWeight = if (scrubPositionMs != null) FontWeight.Bold else FontWeight.Medium,
                color = if (scrubPositionMs != null) palette.text else palette.textMuted,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatDuration(durationMs),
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
                contentDescription = viewModel.translate("jumpToTime"),
                tint = palette.textSecondary,
            )
        }
    }
}

internal fun formatSpeedLabel(speed: Float): String =
    if (speed == speed.toLong().toFloat()) speed.toLong().toString() + ".0" else speed.toString()

@Composable
private fun SpeedDialog(viewModel: AppViewModel, speed: Float, onClose: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val draftSpeedState = remember { mutableStateOf<Float?>(null) }
    var draftSpeed by draftSpeedState
    var isDraftCommitted by remember { mutableStateOf(false) }
    LaunchedEffect(speed, draftSpeed, isDraftCommitted) {
        val pendingSpeed = draftSpeed
        if (pendingSpeed != null) {
            if (pendingSpeed == speed) {
                draftSpeed = null; isDraftCommitted = false
            } else if (isDraftCommitted) {
                // A committed value that never flows back must not mask reality.
                delay(DRAFT_SETTLE_TIMEOUT_MS)
                if (draftSpeedState.value == pendingSpeed) draftSpeed = null
            }
        }
    }
    val speedState = rememberUpdatedState(speed)
    val displayedSpeed = draftSpeed ?: speed
    AlertDialog(
        onDismissRequest = { haptics.tap(); onClose() },
        containerColor = pulsePalette.elevated,
        shape = RoundedCornerShape(PulseTokens.RadiusDialog),
        title = { Text(viewModel.translate("playbackSpeed"), color = pulsePalette.text) },
        text = {
            Column {
                Text(
                    "${formatSpeedLabel(displayedSpeed)}x",
                    style = MaterialTheme.typography.headlineSmall.tabular,
                    color = pulsePalette.text,
                )
                PulseSlider(
                    value = displayedSpeed,
                    onValueChange = { isDraftCommitted = false; draftSpeed = Math.round(it * SPEED_STEP_DIVISOR) / SPEED_STEP_DIVISOR },
                    onValueChangeFinished = {
                        val committedSpeed = draftSpeedState.value
                        if (committedSpeed != null && committedSpeed != speedState.value) {
                            isDraftCommitted = true
                            viewModel.setSpeed(committedSpeed)
                            viewModel.commitSpeed()
                        } else {
                            draftSpeed = null; isDraftCommitted = false
                        }
                    },
                    onValueChangeCancelled = { draftSpeed = null; isDraftCommitted = false },
                    valueRange = 0.5f..2f,
                    contentDescription = viewModel.translate("playbackSpeed"),
                )
                PulseSpeedChips(
                    presets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
                    selected = displayedSpeed,
                    label = { formatSpeedLabel(it) },
                    onSelect = { draftSpeed = null; isDraftCommitted = false; viewModel.setSpeed(it); viewModel.commitSpeed() },
                )
            }
        },
        confirmButton = { PulseTextButton(onClick = { onClose() }) { Text(viewModel.translate("close")) } },
    )
}

/** Sleep countdown label only; the timer runs in the service, the 1s tick stays in this leaf. */
@Composable
private fun SleepRemainingText(
    viewModel: AppViewModel,
    deadlineMs: Long,
    style: TextStyle,
    color: Color,
    showPrefix: Boolean = true,
) {
    var nowMs by remember(deadlineMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(deadlineMs) {
        while (deadlineMs > 0L) {
            nowMs = System.currentTimeMillis()
            if (nowMs >= deadlineMs) break
            delay(1_000L)
        }
    }
    val remaining = SleepRemaining.format(deadlineMs, nowMs) ?: return
    Text(
        if (showPrefix) viewModel.translate("timerRemaining", remaining) else remaining,
        style = style.tabular,
        color = color,
    )
}

/** Sleep timer dialog. Selection applies on Start, not on tap. */
@Composable
private fun SleepDialog(viewModel: AppViewModel, onClose: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val sleepDeadline by viewModel.sleepDeadline.collectAsStateWithLifecycle()
    val sleepEndOfTrack by viewModel.sleepEndOfTrack.collectAsStateWithLifecycle()
    val isSleepTimerActive = sleepDeadline > 0L || sleepEndOfTrack

    // Preset minutes; -1 means end of track.
    val presetMinutes = listOf(15, 30, 45, 60, 120, -1)
    var selectedPreset by remember { mutableStateOf<Int?>(null) }
    var isCustomTimeSelected by remember { mutableStateOf(false) }
    var customHours by remember { mutableStateOf(0) }
    var customMinutes by remember { mutableStateOf(30) }
    var customSeconds by remember { mutableStateOf(0) }
    val customDurationMs = TimeSeek.fromHms(customHours, customMinutes, customSeconds)
    val canStart = if (isCustomTimeSelected) customDurationMs > 0L else selectedPreset != null

    Dialog(onDismissRequest = { haptics.tap(); onClose() }) {
        // Scrollable so the wheels cannot push buttons off a short screen.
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
            Text(viewModel.translate("sleepTimer"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = palette.text)
            Spacer(Modifier.height(PulseTokens.Space1))
            when {
                sleepDeadline > 0L -> SleepRemainingText(
                    viewModel,
                    sleepDeadline,
                    MaterialTheme.typography.bodySmall,
                    palette.accentLight,
                )
                sleepEndOfTrack -> Text(
                    viewModel.translate("sleepEndOfTrack"),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentLight,
                    textAlign = TextAlign.Center,
                )
                else -> Text(
                    viewModel.translate("sleepTimerSetTime"),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(PulseTokens.Space5))

            for (row in presetMinutes.chunked(3)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
                    for (presetMinutesValue in row) {
                        val isSelected = !isCustomTimeSelected && selectedPreset == presetMinutesValue
                        val (labelValue, labelUnit) = when (presetMinutesValue) {
                            -1 -> "" to viewModel.translate("sleepEndOfTrack")
                            60 -> "1" to viewModel.translate("hourLabel")
                            120 -> "2" to viewModel.translate("hourLabel")
                            else -> presetMinutesValue.toString() to viewModel.translate("minuteLabel")
                        }
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(PulseTokens.Radius2))
                                .background(if (isSelected) palette.elevated else palette.interactive)
                                .border(
                                    1.dp,
                                    if (isSelected) PulseTokens.Accent else palette.border,
                                    RoundedCornerShape(PulseTokens.Radius2),
                                )
                                .pulseClickable { selectedPreset = presetMinutesValue; isCustomTimeSelected = false }
                                .padding(vertical = PulseTokens.Space3),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (presetMinutesValue == -1) {
                                Icon(
                                    Icons.Filled.MusicNote,
                                    contentDescription = null,
                                    tint = if (isSelected) PulseTokens.Accent else palette.text,
                                )
                            } else {
                                Text(
                                    labelValue,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) palette.accentLight else palette.text,
                                )
                            }
                            Text(
                                labelUnit,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) palette.accentLight else palette.textSecondary,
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
                    .background(if (isCustomTimeSelected) PulseTokens.Accent.copy(alpha = 0.12f) else Color.Transparent)
                    .pulseClickable { isCustomTimeSelected = true; selectedPreset = null }
                    .padding(vertical = PulseTokens.Space3),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Speed,
                    contentDescription = null,
                    tint = if (isCustomTimeSelected) PulseTokens.Accent else palette.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.size(PulseTokens.Space2))
                Text(
                    if (isCustomTimeSelected) TimeSeek.format(customDurationMs) else viewModel.translate("customTime"),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCustomTimeSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isCustomTimeSelected) palette.accentLight else palette.textSecondary,
                )
            }
            if (isCustomTimeSelected) {
                Spacer(Modifier.height(PulseTokens.Space3))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PulseTokens.Radius2))
                        .background(palette.bg)
                        .padding(PulseTokens.Space3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WheelPicker(customHours, 23, viewModel.translate("hourLabel"), { customHours = it }, Modifier.weight(1f))
                    Text(":", style = MaterialTheme.typography.titleLarge, color = palette.textMuted)
                    WheelPicker(customMinutes, 59, viewModel.translate("minuteLabel"), { customMinutes = it }, Modifier.weight(1f))
                    Text(":", style = MaterialTheme.typography.titleLarge, color = palette.textMuted)
                    WheelPicker(customSeconds, 59, viewModel.translate("secondLabel"), { customSeconds = it }, Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(PulseTokens.Space5))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space3)) {
                if (isSleepTimerActive) {
                    PulseButton(
                        onClick = { viewModel.stopSleep(); onClose() },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) { Text(viewModel.translate("stopTimer")) }
                }
                PulseTextButton(onClick = { onClose() }, modifier = Modifier.weight(1f)) { Text(viewModel.translate("cancel")) }
                PulseButton(
                    kind = HapticKind.CONFIRM,
                    onClick = {
                        when {
                            isCustomTimeSelected -> viewModel.startSleepTimed(customDurationMs)
                            selectedPreset == -1 -> viewModel.startSleepEndOfTrack()
                            selectedPreset != null -> viewModel.startSleepTimed(selectedPreset!! * 60_000L)
                        }
                        onClose()
                    },
                    enabled = canStart,
                    modifier = Modifier.weight(1f),
                ) { Text(if (isSleepTimerActive) viewModel.translate("update") else viewModel.translate("start")) }
            }
        }
        }
    }
}

/** Precise-seek dialog (h:m:s wheels). Jump clamps into the track. */
@Composable
private fun TimeJumpDialog(viewModel: AppViewModel, onClose: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val durationMs = snapshot.durationMs
    val initialPosition = remember { TimeSeek.toHms(snapshot.positionMs) }
    var hours by remember { mutableStateOf(initialPosition.first) }
    var minutes by remember { mutableStateOf(initialPosition.second) }
    var seconds by remember { mutableStateOf(initialPosition.third) }
    val selectedMs = TimeSeek.fromHms(hours, minutes, seconds)
    val isSelectionValid = TimeSeek.isValid(selectedMs, durationMs)
    val maxHours = (durationMs / 3_600_000L).toInt().coerceAtLeast(0)

    Dialog(onDismissRequest = { haptics.tap(); onClose() }) {
        PulseDialogSurface {
        Column(Modifier.fillMaxWidth()) {
            Text(viewModel.translate("jumpToTime"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = palette.text)
            Spacer(Modifier.height(PulseTokens.Space1))
            Text(
                viewModel.translate("totalDuration", TimeSeek.format(durationMs)),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(PulseTokens.Space4))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                WheelPicker(hours, maxHours, viewModel.translate("hourLabel"), { hours = it }, Modifier.weight(1f))
                Text(":", style = MaterialTheme.typography.headlineSmall, color = palette.textMuted)
                WheelPicker(minutes, 59, viewModel.translate("minuteLabel"), { minutes = it }, Modifier.weight(1f))
                Text(":", style = MaterialTheme.typography.headlineSmall, color = palette.textMuted)
                WheelPicker(seconds, 59, viewModel.translate("secondLabel"), { seconds = it }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(PulseTokens.Space3))
            Text(
                TimeSeek.format(selectedMs),
                style = MaterialTheme.typography.headlineMedium.tabular,
                color = if (isSelectionValid) palette.text else MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!isSelectionValid) {
                Spacer(Modifier.height(PulseTokens.Space2))
                Text(
                    viewModel.translate("timeExceedsDuration"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(PulseTokens.Space5))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PulseTextButton(onClick = { onClose() }) { Text(viewModel.translate("cancel")) }
                Spacer(Modifier.size(PulseTokens.Space3))
                PulseButton(
                    kind = HapticKind.CONFIRM,
                    onClick = {
                        viewModel.seekTo(TimeSeek.clamp(selectedMs, durationMs))
                        onClose()
                    },
                    enabled = isSelectionValid,
                ) { Text(viewModel.translate("jump")) }
            }
        }
        }
    }
}

private const val AMBIENT_EXTRA_DELAY_MS = 60L
private const val SCRUB_SETTLE_TOLERANCE_MS = 2_000L
private const val SCRUB_TARGET_HOLD_MS = 1_500L
private const val DRAFT_SETTLE_TIMEOUT_MS = 600L
private const val SPEED_STEP_DIVISOR = 20f

@Composable
private fun DisabledTransportButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
) {
    PulseIconButton(onClick = {}, enabled = false, modifier = Modifier.size(PulseTokens.MinTouchTarget)) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(26.dp))
    }
}
