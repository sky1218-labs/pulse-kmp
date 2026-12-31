package dev.pulse.kmp.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.pulse.kmp.BuildConfig
import dev.pulse.kmp.agent.DebugControlSeam
import kotlinx.coroutines.delay

private fun Screen.stableKey(): String = when (this) {
    Screen.Home -> "home"
    Screen.Player -> "player"
    Screen.Playlists -> "playlists"
    Screen.Favorites -> "favorites"
    is Screen.PlaylistDetail -> "playlist:$id"
    Screen.Scanner -> "scanner"
    Screen.Settings -> "settings"
}

private fun screenFromKey(key: String): Screen = when {
    key == "player" -> Screen.Player
    key == "playlists" -> Screen.Playlists
    key == "favorites" -> Screen.Favorites
    key.startsWith("playlist:") -> Screen.PlaylistDetail(key.removePrefix("playlist:"))
    key == "scanner" -> Screen.Scanner
    key == "settings" -> Screen.Settings
    else -> Screen.Home
}

sealed interface Screen {
    data object Home : Screen
    data object Player : Screen
    data object Playlists : Screen
    data object Favorites : Screen
    data class PlaylistDetail(val id: String) : Screen
    data object Scanner : Screen
    data object Settings : Screen
}

private fun <T> screenTween() = tween<T>(PulseTokens.MotionMediumMs, easing = PulseTokens.EaseOut)

/** App shell + MiniPlayer pill (the only glass surface). Lists need [PulseTokens.MiniPlayerClearance] bottom padding. */
@Composable
fun PulseApp(
    viewModel: AppViewModel,
    hasAudioPermission: Boolean,
    onRequestPermission: () -> Unit,
) {
    val toast by viewModel.toast.collectAsStateWithLifecycle()
    val backStack = rememberSaveable(
        saver = listSaver<SnapshotStateList<Screen>, String>(
            save = { stack -> stack.map { it.stableKey() } },
            restore = { keys ->
                mutableStateListOf<Screen>().apply {
                    addAll(keys.map { screenFromKey(it) })
                    if (isEmpty()) add(Screen.Home)
                }
            },
        ),
    ) { mutableStateListOf<Screen>(Screen.Home) }
    var isForwardNavigation by rememberSaveable { mutableStateOf(true) }
    val screen = backStack.last()
    val stateHolder = rememberSaveableStateHolder()
    val hazeState = rememberHazeState()
    // Suspend MiniPlayer blur during transitions — Haze re-render janks slides (docs/DECISIONS.md (j)).
    var isTransitioning by remember { mutableStateOf(false) }
    LaunchedEffect(screen) {
        isTransitioning = true
        delay(PulseTokens.MotionMediumMs + 40L)
        isTransitioning = false
    }

    fun push(next: Screen) {
        if (backStack.last() == next) return
        isForwardNavigation = true
        backStack.add(next)
    }
    fun pop() {
        if (backStack.size <= 1) return
        isForwardNavigation = false
        backStack.removeAt(backStack.lastIndex)
    }

    // Debug agent seam: inert in release (nothing calls these there).
    SideEffect { DebugControlSeam.currentScreenName = screen.stableKey() }
    DisposableEffect(Unit) {
        val navigate: (String) -> Boolean = { name ->
            val target = when (name) {
                "home" -> Screen.Home
                "player" -> Screen.Player
                "playlists" -> Screen.Playlists
                "favorites" -> Screen.Favorites
                "scanner" -> Screen.Scanner
                "settings" -> Screen.Settings
                else -> name.removePrefix("playlist:")
                    .takeIf { name.startsWith("playlist:") && it.isNotBlank() }
                    ?.let { Screen.PlaylistDetail(it) }
            }
            if (target == null) {
                false
            } else {
                push(target)
                true
            }
        }
        val back: () -> Boolean = {
            if (backStack.size <= 1) {
                false
            } else {
                pop()
                true
            }
        }
        DebugControlSeam.onNavigateToScreen = navigate
        DebugControlSeam.onNavigateBack = back
        onDispose {
            if (DebugControlSeam.onNavigateToScreen === navigate) {
                DebugControlSeam.onNavigateToScreen = null
            }
            if (DebugControlSeam.onNavigateBack === back) {
                DebugControlSeam.onNavigateBack = null
            }
        }
    }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // Resume-to-player must never yank the user out of Settings/Scanner
    // (permission/installer flows return via ON_RESUME) or stack a second Player.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        val current = backStack.last()
        if (settings.navigateToPlayerOnResume &&
            viewModel.snapshot.value.isPlaying &&
            current != Screen.Player &&
            current != Screen.Settings &&
            current != Screen.Scanner &&
            Screen.Player !in backStack
        ) {
            push(Screen.Player)
        }
    }

    PulseTheme(darkTheme = settings.darkMode ?: androidx.compose.foundation.isSystemInDarkTheme()) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalPulseHapticsEnabled provides settings.hapticsEnabled,
        ) {
            // Inside the provider so the Settings haptics switch gates it too.
            val backHaptics = rememberPulseHaptics()
            BackHandler(enabled = backStack.size > 1) { backHaptics.tap(); pop() }
            Surface(
                Modifier.fillMaxSize().semantics { testTagsAsResourceId = BuildConfig.DEBUG },
                color = pulsePalette.bg,
            ) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    AnimatedContent(
                        targetState = screen,
                        modifier = Modifier.fillMaxSize().hazeSource(hazeState),
                        transitionSpec = {
                            // No size animation (layout thrash); opaque screens slide full-width.
                            val noSize = SizeTransform(clip = false) { _, _ -> tween(0) }
                            when {
                                targetState == Screen.Player ->
                                    (slideInVertically(screenTween()) { it } togetherWith
                                        slideOutVertically(screenTween()) { -it }).using(noSize)
                                initialState == Screen.Player ->
                                    (slideInVertically(screenTween()) { -it } togetherWith
                                        slideOutVertically(screenTween()) { it }).using(noSize)
                                isForwardNavigation ->
                                    (slideInHorizontally(screenTween()) { it } togetherWith
                                        slideOutHorizontally(screenTween()) { -it }).using(noSize)
                                else ->
                                    (slideInHorizontally(screenTween()) { -it } togetherWith
                                        slideOutHorizontally(screenTween()) { it }).using(noSize)
                            }
                        },
                        label = "screen",
                    ) { currentScreen ->
                        // AnimatedContent may measure unbounded height; opaque bg stops show-through.
                        Box(Modifier.fillMaxSize().background(pulsePalette.bg)) {
                            stateHolder.SaveableStateProvider(currentScreen.stableKey()) {
                                when (currentScreen) {
                                    Screen.Home -> HomeScreen(
                                        viewModel,
                                        onNavigateToScanner = { push(Screen.Scanner) },
                                        onNavigateToPlaylists = { push(Screen.Playlists) },
                                        onNavigateToSettings = { push(Screen.Settings) },
                                        onOpenPlayer = { push(Screen.Player) },
                                    )
                                    Screen.Player -> PlayerScreen(viewModel, onNavigateBack = { pop() })
                                    Screen.Playlists -> PlaylistsScreen(
                                        viewModel,
                                        onNavigateBack = { pop() },
                                        onOpenPlaylist = { push(Screen.PlaylistDetail(it)) },
                                        onOpenFavorites = { push(Screen.Favorites) },
                                    )
                                    Screen.Favorites -> FavoritesScreen(
                                        viewModel,
                                        onNavigateBack = { pop() },
                                        onOpenPlayer = { push(Screen.Player) },
                                    )
                                    is Screen.PlaylistDetail -> PlaylistDetailScreen(
                                        viewModel,
                                        currentScreen.id,
                                        onNavigateBack = { pop() },
                                        onOpenPlayer = { push(Screen.Player) },
                                    )
                                    Screen.Scanner -> ScannerScreen(
                                        viewModel,
                                        onNavigateBack = { pop() },
                                        hasAudioPermission,
                                        onRequestPermission,
                                    )
                                    Screen.Settings -> SettingsScreen(
                                        viewModel,
                                        onNavigateBack = { pop() },
                                        onNavigateToScanner = { push(Screen.Scanner) },
                                    )
                                }
                            }
                        }
                    }
                    if (screen != Screen.Player) {
                        MiniPlayer(
                            viewModel,
                            hazeState = hazeState,
                            blurEnabled = !isTransitioning,
                            onOpenPlayer = { push(Screen.Player) },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                    if (toast != null) {
                        Text(
                            toast!!,
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = PulseTokens.MiniPlayerClearance)
                                .widthIn(max = PulseTokens.ToastMaxWidth)
                                .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                                .background(pulsePalette.elevated)
                                .border(1.dp, pulsePalette.border, RoundedCornerShape(PulseTokens.RadiusPill))
                                .padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                            color = pulsePalette.text,
                            textAlign = TextAlign.Center,
                        )
                    }
                    UpdateFlowDialog(viewModel)
                    ResumePromptDialog(viewModel)
                }
            }
        }
    }
}

/** Floating glass pill (Haze blur). Glass-token fill keeps it readable when blur is unavailable. */
@Composable
private fun MiniPlayer(
    viewModel: AppViewModel,
    hazeState: HazeState,
    blurEnabled: Boolean,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Narrow flows only: position ticks recompose the progress leaf, not the pill.
    val playback by viewModel.currentPlaying.collectAsStateWithLifecycle()
    // Suspend blur under the resume prompt too: Haze re-render janks it (DECISIONS (j)/(ay)).
    val resumePrompt by viewModel.resumePrompt.collectAsStateWithLifecycle()
    val selected by viewModel.selectedTrack.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val track = queue.firstOrNull { it.id == playback.first }
        ?: tracks.firstOrNull { it.id == playback.first }
        ?: selected ?: return
    val hasPlayIntent = playback.second
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(PulseTokens.RadiusMini)
    // Blur needs RenderEffect (API 31+); below that skip Haze, keep glass fill.
    val blurModifier = if (blurEnabled && resumePrompt == null && Build.VERSION.SDK_INT >= 31) {
        Modifier.hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle { blurRadius(PulseTokens.MiniPlayerBlurRadius) },
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .testTag("mini_player")
            .fillMaxWidth()
            .padding(PulseTokens.MiniPlayerMargin)
            .height(PulseTokens.MiniPlayerHeight)
            .shadow(8.dp, shape)
            .clip(shape)
            .then(blurModifier)
            .background(palette.glassBg)
            .border(1.dp, palette.glassBorder, shape)
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(interactionSource = interaction, indication = null) { onOpenPlayer() },
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = PulseTokens.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(track.playableUri, PulseTokens.MiniPlayerArtSize.value.toInt())
            Spacer(Modifier.width(PulseTokens.Space3))
            // Marquee only on overflow (docs/DECISIONS.md (ag)); the tap
            // target is the outer Box — basicMarquee takes no pointer input.
            Column(Modifier.weight(1f)) {
                MarqueeText(
                    track.displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.text,
                    modifier = Modifier.fillMaxWidth(),
                )
                MarqueeText(
                    track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            PulseIconButton(onClick = { viewModel.togglePlay() }) {
                Icon(
                    if (hasPlayIntent) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = viewModel.translate(if (hasPlayIntent) "pause" else "play"),
                    tint = palette.text,
                )
            }
        }
        MiniPlayerProgress(viewModel, Modifier.align(Alignment.BottomStart))
    }
}

/** Progress bar leaf: the only MiniPlayer part position ticks recompose. */
@Composable
private fun MiniPlayerProgress(viewModel: AppViewModel, modifier: Modifier = Modifier) {
    val fraction by viewModel.progressFraction.collectAsStateWithLifecycle()
    val palette = pulsePalette
    LinearProgressIndicator(
        progress = { fraction },
        modifier = modifier.fillMaxWidth().height(PulseTokens.MiniPlayerProgressHeight),
        color = palette.sliderFill,
        trackColor = palette.sliderTrack,
    )
}

/**
 * Update flow in one dialog host: swapping content inside one window keeps
 * the dim from dropping and reappearing between states.
 */
@Composable
private fun UpdateFlowDialog(viewModel: AppViewModel) {
    val state by viewModel.updateState.collectAsStateWithLifecycle()
    val haptics = rememberPulseHaptics()
    val context = androidx.compose.ui.platform.LocalContext.current
    var canInstall by remember { mutableStateOf(viewModel.canInstallUpdates()) }
    // Saveable: recreation must not relaunch an already-fired installer intent.
    var installLaunchedFor by rememberSaveable { mutableStateOf<String?>(null) }

    // Re-check on resume: returning from unknown-sources settings must take effect.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        canInstall = viewModel.canInstallUpdates()
    }
    androidx.compose.runtime.LaunchedEffect(state, canInstall) {
        val downloaded = state as? UpdateState.Downloaded
        if (downloaded == null) {
            // Leaving Downloaded (dismissed, re-checking) re-arms the
            // auto-launch, so a fresh download of the same version can
            // open the installer again instead of only the button.
            installLaunchedFor = null
        } else {
            // File identity, not just version: a re-downloaded package
            // counts as new even when the version string is unchanged.
            val downloadKey = downloaded.info.version + "@" + downloaded.file.lastModified()
            if (canInstall && installLaunchedFor != downloadKey) {
                installLaunchedFor = downloadKey
                viewModel.updateInstallIntent()?.let { context.startActivity(it) }
            }
        }
    }

    val updateState = state
    if (updateState is UpdateState.Idle) return

    AlertDialog(
        onDismissRequest = { haptics.tap(); if (updateState is UpdateState.Downloading) viewModel.cancelUpdateDownload() else viewModel.resetUpdateState() },
        title = {
            Text(
                viewModel.translate(
                    when (updateState) {
                        UpdateState.Checking, UpdateState.UpToDate -> "checkForUpdates"
                        else -> "updateAvailable"
                    },
                ),
            )
        },
        text = {
            when (updateState) {
                UpdateState.Checking -> Text(viewModel.translate("updateChecking"))
                is UpdateState.Available -> Column {
                    Text("Pulse v" + updateState.info.version)
                    val notes = updateState.info.notes.trim()
                    if (notes.isNotEmpty()) {
                        Column(
                            Modifier
                                .padding(top = PulseTokens.Space2)
                                .heightIn(max = PulseTokens.DialogListMaxHeight)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            MarkdownView(notes)
                        }
                    }
                    PulseTextButton(onClick = { viewModel.ignoreUpdateVersion(updateState.info.version) }) {
                        Text(viewModel.translate("ignoreThisVersion"))
                    }
                }
                is UpdateState.Downloading -> Column {
                    Text(viewModel.translate("updateDownloading", updateState.percent))
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { updateState.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
                        color = pulsePalette.sliderFill,
                        trackColor = pulsePalette.sliderTrack,
                    )
                }
                is UpdateState.Downloaded -> Text(
                    viewModel.translate(if (canInstall) "updateInstall" else "updateNeedsPermission"),
                )
                is UpdateState.Failed -> Text(updateState.message)
                UpdateState.UpToDate -> Text(viewModel.translate("updateUpToDate"))
                UpdateState.Idle -> {}
            }
        },
        confirmButton = {
            when (updateState) {
                UpdateState.Checking, UpdateState.UpToDate -> PulseTextButton(
                    onClick = { viewModel.resetUpdateState() },
                ) { Text(viewModel.translate(if (updateState is UpdateState.UpToDate) "close" else "updateLater")) }
                is UpdateState.Available, is UpdateState.Failed -> PulseTextButton(
                    kind = HapticKind.CONFIRM,
                    onClick = { viewModel.startUpdateDownload() },
                ) { Text(viewModel.translate("downloadUpdate")) }
                is UpdateState.Downloading -> PulseTextButton(
                    onClick = { viewModel.cancelUpdateDownload() },
                ) { Text(viewModel.translate("cancel")) }
                is UpdateState.Downloaded -> if (canInstall) {
                    PulseTextButton(
                        kind = HapticKind.CONFIRM,
                        onClick = {
                            installLaunchedFor = updateState.info.version + "@" + updateState.file.lastModified()
                            viewModel.updateInstallIntent()?.let { context.startActivity(it) }
                        },
                    ) { Text(viewModel.translate("updateInstall")) }
                } else {
                    PulseTextButton(
                        onClick = { context.startActivity(viewModel.unknownSourcesIntent()) },
                    ) { Text(viewModel.translate("updateOpenSettings")) }
                }
                UpdateState.Idle -> {}
            }
        },
        dismissButton = {
            when (updateState) {
                is UpdateState.Available, is UpdateState.Failed, is UpdateState.Downloaded ->
                    PulseTextButton(onClick = { viewModel.resetUpdateState() }) {
                        Text(viewModel.translate("updateLater"))
                    }
                else -> {}
            }
        },
    )
}

/**
 * Jump-or-restart prompt (DECISIONS (as)): dismiss and the 10-second timeout
 * restart from the beginning; only the jump button seeks to the saved position.
 */
@Composable
private fun ResumePromptDialog(viewModel: AppViewModel) {
    val prompt by viewModel.resumePrompt.collectAsStateWithLifecycle()
    val current = prompt ?: return
    val haptics = rememberPulseHaptics()
    // Countdown is read only by leaf composables, so ticks skip the dialog (DECISIONS (ay)).
    val remainingMs = remember(current.promptDeadlineMs) {
        mutableLongStateOf(
            (current.promptDeadlineMs - System.currentTimeMillis()).coerceAtLeast(0L),
        )
    }
    LaunchedEffect(current.promptDeadlineMs) {
        while (true) {
            remainingMs.longValue =
                (current.promptDeadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
            if (remainingMs.longValue <= 0L) break
            delay(100L)
        }
    }
    val savedText = formatDuration(current.savedPositionMs)
    AlertDialog(
        onDismissRequest = { haptics.tap(); viewModel.answerResumePrompt(jump = false) },
        title = { Text(viewModel.translate("resumePromptTitle")) },
        text = {
            Column {
                Text(current.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    viewModel.translate("resumePromptBody", savedText),
                    Modifier.padding(top = PulseTokens.Space2),
                )
                ResumePromptCountdownBar(remainingMs)
            }
        },
        confirmButton = {
            PulseButton(onClick = { viewModel.answerResumePrompt(jump = true) }) {
                Text(viewModel.translate("resumePromptJump", savedText))
            }
        },
        dismissButton = {
            PulseOutlinedButton(onClick = { viewModel.answerResumePrompt(jump = false) }) {
                ResumePromptRestartLabel(viewModel, remainingMs)
            }
        },
    )
}

/** Countdown bar leaf: the only dialog part the 100ms tick recomposes. */
@Composable
private fun ResumePromptCountdownBar(remainingMs: State<Long>) {
    LinearProgressIndicator(
        progress = {
            (remainingMs.value.toFloat() /
                dev.pulse.kmp.data.ResumeLogic.PROMPT_TIMEOUT_MS.toFloat())
                .coerceIn(0f, 1f)
        },
        modifier = Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
        color = pulsePalette.sliderFill,
        trackColor = pulsePalette.sliderTrack,
    )
}

/** Restart label leaf: recomposes only when the displayed second changes. */
@Composable
private fun ResumePromptRestartLabel(viewModel: AppViewModel, remainingMs: State<Long>) {
    val secondsLeft by remember {
        derivedStateOf { ((remainingMs.value + 999L) / 1000L).toInt() }
    }
    Text(viewModel.translate("resumePromptRestart") + " (" + secondsLeft + ")")
}
