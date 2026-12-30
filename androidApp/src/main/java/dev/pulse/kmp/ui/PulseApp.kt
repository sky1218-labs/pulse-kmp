package dev.pulse.kmp.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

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
    vm: AppViewModel,
    hasAudioPermission: Boolean,
    requestPermission: () -> Unit,
) {
    val toast by vm.toast.collectAsStateWithLifecycle()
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
    var forward by rememberSaveable { mutableStateOf(true) }
    val screen = backStack.last()
    val stateHolder = rememberSaveableStateHolder()
    val hazeState = rememberHazeState()
    // Suspend MiniPlayer blur during transitions — Haze re-render janks slides (docs/DECISIONS.md (j)).
    var transitioning by remember { mutableStateOf(false) }
    LaunchedEffect(screen) {
        transitioning = true
        delay(PulseTokens.MotionMediumMs + 40L)
        transitioning = false
    }

    fun push(next: Screen) {
        if (backStack.last() == next) return
        forward = true
        backStack.add(next)
    }
    fun pop() {
        if (backStack.size <= 1) return
        forward = false
        backStack.removeAt(backStack.lastIndex)
    }


    val settings by vm.settings.collectAsStateWithLifecycle()
    // On resume while playing, jump to player (setting-gated). Never yank
    // the user out of Settings/Scanner (permission and installer flows
    // return through ON_RESUME) and never stack a second Player.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        val current = backStack.last()
        if (settings.navigateToPlayerOnResume &&
            vm.snapshot.value.playing &&
            current != Screen.Player &&
            current != Screen.Settings &&
            current != Screen.Scanner &&
            Screen.Player !in backStack
        ) {
            push(Screen.Player)
        }
    }

    PulseTheme(darkTheme = settings.darkMode ?: androidx.compose.foundation.isSystemInDarkTheme()) {
      // Haptics master switch: one local feeds all rememberPulseHaptics().
      androidx.compose.runtime.CompositionLocalProvider(
          LocalPulseHapticsEnabled provides settings.hapticsEnabled,
      ) {
        // Inside the provider so the Settings haptics switch gates it too.
        val backHaptics = rememberPulseHaptics()
        BackHandler(enabled = backStack.size > 1) { backHaptics.tap(); pop() }
        Surface(Modifier.fillMaxSize(), color = pulsePalette.bg) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                AnimatedContent(
                    targetState = screen,
                    modifier = Modifier.fillMaxSize().hazeSource(hazeState),
                    transitionSpec = {
                        // No size animation for full-screen content (layout
                        // thrash). Every screen is opaque and slides a full
                        // width so nothing shows through mid-transition.
                        val noSize = SizeTransform(clip = false) { _, _ -> tween(0) }
                        when {
                            targetState == Screen.Player ->
                                (slideInVertically(screenTween()) { it } togetherWith
                                    slideOutVertically(screenTween()) { -it }).using(noSize)
                            initialState == Screen.Player ->
                                (slideInVertically(screenTween()) { -it } togetherWith
                                    slideOutVertically(screenTween()) { it }).using(noSize)
                            forward ->
                                (slideInHorizontally(screenTween()) { it } togetherWith
                                    slideOutHorizontally(screenTween()) { -it }).using(noSize)
                            else ->
                                (slideInHorizontally(screenTween()) { -it } togetherWith
                                    slideOutHorizontally(screenTween()) { it }).using(noSize)
                        }
                    },
                    label = "screen",
                ) { s ->
                    // AnimatedContent may measure with unbounded height (Column
                    // weight would crash); opaque bg stops show-through on slide.
                    Box(Modifier.fillMaxSize().background(pulsePalette.bg)) {
                        stateHolder.SaveableStateProvider(s.stableKey()) {
                            when (s) {
                                Screen.Home -> HomeScreen(
                                    vm,
                                    goScanner = { push(Screen.Scanner) },
                                    goPlaylists = { push(Screen.Playlists) },
                                    goSettings = { push(Screen.Settings) },
                                    openPlayer = { push(Screen.Player) },
                                )
                                Screen.Player -> PlayerScreen(vm, goBack = { pop() })
                                Screen.Playlists -> PlaylistsScreen(
                                    vm,
                                    goBack = { pop() },
                                    openPlaylist = { push(Screen.PlaylistDetail(it)) },
                                    openFavorites = { push(Screen.Favorites) },
                                )
                                Screen.Favorites -> FavoritesScreen(
                                    vm,
                                    goBack = { pop() },
                                    openPlayer = { push(Screen.Player) },
                                )
                                is Screen.PlaylistDetail -> PlaylistDetailScreen(
                                    vm,
                                    s.id,
                                    goBack = { pop() },
                                    openPlayer = { push(Screen.Player) },
                                )
                                Screen.Scanner -> ScannerScreen(
                                    vm,
                                    goBack = { pop() },
                                    hasAudioPermission,
                                    requestPermission,
                                )
                                Screen.Settings -> SettingsScreen(
                                    vm,
                                    goBack = { pop() },
                                    goScanner = { push(Screen.Scanner) },
                                )
                            }
                        }
                    }
                }
                if (screen != Screen.Player) {
                    MiniPlayer(
                        vm,
                        hazeState = hazeState,
                        blurEnabled = !transitioning,
                        openPlayer = { push(Screen.Player) },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
                if (toast != null) {
                    Text(
                        toast!!,
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = PulseTokens.MiniPlayerClearance)
                            .widthIn(max = 320.dp)
                            .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                            .background(pulsePalette.elevated)
                            .border(1.dp, pulsePalette.border, RoundedCornerShape(PulseTokens.RadiusPill))
                            .padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2)
                            // Screen readers announce the toast.
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = pulsePalette.text,
                        textAlign = TextAlign.Center,
                    )
                }
                UpdateFlowDialog(vm)
                ResumePromptDialog(vm)
            }
        }
      }
    }
}

/** Floating glass pill (Haze blur). Glass-token fill keeps it readable when blur is unavailable. */
@Composable
private fun MiniPlayer(
    vm: AppViewModel,
    hazeState: HazeState,
    blurEnabled: Boolean,
    openPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Narrow flows only: position ticks must not recompose the whole
    // pill (blur included); the progress bar leaf collects them.
    val playback by vm.currentPlaying.collectAsStateWithLifecycle()
    // Suspend blur while the resume prompt dialog is up, same as during
    // screen transitions: Haze re-render behind the dialog janks its
    // enter animation and countdown (DECISIONS (j)/(ay)).
    val resumePrompt by vm.resumePrompt.collectAsStateWithLifecycle()
    val selected by vm.selectedTrack.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val track = queue.firstOrNull { it.id == playback.first }
        ?: tracks.firstOrNull { it.id == playback.first }
        ?: selected ?: return
    val playing = playback.second
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(PulseTokens.RadiusMini)
    // Blur needs RenderEffect (API 31+); below that skip Haze, keep glass fill.
    val blurModifier = if (blurEnabled && resumePrompt == null && Build.VERSION.SDK_INT >= 31) {
        Modifier.hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle { blurRadius(20.dp) },
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(PulseTokens.MiniPlayerMargin)
            .height(PulseTokens.MiniPlayerHeight)
            .shadow(8.dp, shape)
            .clip(shape)
            .then(blurModifier)
            .background(palette.glassBg)
            .border(1.dp, palette.glassBorder, shape)
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(interactionSource = interaction, indication = null) { openPlayer() },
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
            PulseIconButton(onClick = { vm.togglePlay() }) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = vm.t(if (playing) "pause" else "play"),
                    tint = palette.text,
                )
            }
        }
        MiniPlayerProgress(vm, Modifier.align(Alignment.BottomStart))
    }
}

/** Progress bar leaf: the only MiniPlayer part position ticks recompose. */
@Composable
private fun MiniPlayerProgress(vm: AppViewModel, modifier: Modifier = Modifier) {
    val fraction by vm.progressFraction.collectAsStateWithLifecycle()
    val palette = pulsePalette
    LinearProgressIndicator(
        progress = { fraction },
        modifier = modifier.fillMaxWidth().height(2.dp),
        color = palette.sliderFill,
        trackColor = palette.sliderTrack,
    )
}

/**
 * In-app update flow in a single dialog host: state changes swap the
 * content inside one window, so the dim never drops and reappears
 * (the old per-state dialogs flashed, especially on fast networks).
 */
@Composable
private fun UpdateFlowDialog(vm: AppViewModel) {
    val state by vm.updateState.collectAsStateWithLifecycle()
    val haptics = rememberPulseHaptics()
    val context = androidx.compose.ui.platform.LocalContext.current
    var canInstall by remember { mutableStateOf(vm.canInstallUpdates()) }
    // Saveable: activity recreation must not relaunch the installer for a
    // version whose install intent already fired.
    var installLaunchedFor by rememberSaveable { mutableStateOf<String?>(null) }

    // Returning from the unknown-sources settings screen re-checks here;
    // keying only on state would never re-run after the grant.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        canInstall = vm.canInstallUpdates()
    }
    androidx.compose.runtime.LaunchedEffect(state, canInstall) {
        val downloaded = state as? UpdateState.Downloaded
        if (downloaded != null && canInstall && installLaunchedFor != downloaded.info.version) {
            installLaunchedFor = downloaded.info.version
            vm.updateInstallIntent()?.let { context.startActivity(it) }
        }
    }

    val st = state
    if (st is UpdateState.Idle) return

    AlertDialog(
        onDismissRequest = { haptics.tap(); if (st is UpdateState.Downloading) vm.cancelUpdateDownload() else vm.resetUpdateState() },
        title = {
            Text(
                vm.t(
                    when (st) {
                        UpdateState.Checking, UpdateState.UpToDate -> "checkForUpdates"
                        else -> "updateAvailable"
                    },
                ),
            )
        },
        text = {
            when (st) {
                UpdateState.Checking -> Text(vm.t("updateChecking"))
                is UpdateState.Available -> Column {
                    Text("Pulse v" + st.info.version)
                    val notes = st.info.notes.trim()
                    if (notes.isNotEmpty()) {
                        Column(
                            Modifier
                                .padding(top = PulseTokens.Space2)
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            MarkdownView(notes)
                        }
                    }
                    PulseTextButton(onClick = { vm.ignoreUpdateVersion(st.info.version) }) {
                        Text(vm.t("ignoreThisVersion"))
                    }
                }
                is UpdateState.Downloading -> Column {
                    Text(vm.t("updateDownloading", st.percent))
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { st.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = PulseTokens.Space3),
                        color = pulsePalette.sliderFill,
                        trackColor = pulsePalette.sliderTrack,
                    )
                }
                is UpdateState.Downloaded -> Text(
                    vm.t(if (canInstall) "updateInstall" else "updateNeedsPermission"),
                )
                is UpdateState.Failed -> Text(st.message)
                UpdateState.UpToDate -> Text(vm.t("updateUpToDate"))
                UpdateState.Idle -> {}
            }
        },
        confirmButton = {
            when (st) {
                UpdateState.Checking, UpdateState.UpToDate -> PulseTextButton(
                    onClick = { vm.resetUpdateState() },
                ) { Text(vm.t(if (st is UpdateState.UpToDate) "close" else "updateLater")) }
                is UpdateState.Available, is UpdateState.Failed -> PulseTextButton(
                    kind = HapticKind.CONFIRM,
                    onClick = { vm.startUpdateDownload() },
                ) { Text(vm.t("downloadUpdate")) }
                is UpdateState.Downloading -> PulseTextButton(
                    onClick = { vm.cancelUpdateDownload() },
                ) { Text(vm.t("cancel")) }
                is UpdateState.Downloaded -> if (canInstall) {
                    PulseTextButton(
                        kind = HapticKind.CONFIRM,
                        onClick = {
                            installLaunchedFor = st.info.version
                            vm.updateInstallIntent()?.let { context.startActivity(it) }
                        },
                    ) { Text(vm.t("updateInstall")) }
                } else {
                    PulseTextButton(
                        onClick = { context.startActivity(vm.unknownSourcesIntent()) },
                    ) { Text(vm.t("updateOpenSettings")) }
                }
                UpdateState.Idle -> {}
            }
        },
        dismissButton = {
            when (st) {
                is UpdateState.Available, is UpdateState.Failed, is UpdateState.Downloaded ->
                    PulseTextButton(onClick = { vm.resetUpdateState() }) {
                        Text(vm.t("updateLater"))
                    }
                else -> {}
            }
        },
    )
}

/**
 * Jump-or-restart prompt (DECISIONS (as)): shown over any screen when a
 * track with a saved position becomes current. Default, dismiss and
 * the 10-second timeout all restart from the beginning; only the jump
 * button seeks to the saved position. Jump is the filled primary
 * action; restart is secondary and carries the countdown seconds
 * (the timeout default), shown with the progress bar.
 */
@Composable
private fun ResumePromptDialog(vm: AppViewModel) {
    val prompt by vm.resumePrompt.collectAsStateWithLifecycle()
    val current = prompt ?: return
    val haptics = rememberPulseHaptics()
    // Countdown state is read only by leaf composables below, so the
    // 100ms tick never recomposes the whole dialog (DECISIONS (ay)).
    val remainingMs = remember(current.deadlineMs) {
        mutableLongStateOf(
            (current.deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L),
        )
    }
    LaunchedEffect(current.deadlineMs) {
        while (true) {
            remainingMs.longValue =
                (current.deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
            if (remainingMs.longValue <= 0L) break
            delay(100L)
        }
    }
    val savedText = formatDuration(current.savedMs)
    AlertDialog(
        onDismissRequest = { haptics.tap(); vm.answerResumePrompt(jump = false) },
        title = { Text(vm.t("resumePromptTitle")) },
        text = {
            Column {
                Text(current.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    vm.t("resumePromptBody", savedText),
                    Modifier.padding(top = PulseTokens.Space2),
                )
                ResumePromptCountdownBar(remainingMs)
            }
        },
        confirmButton = {
            PulseButton(onClick = { vm.answerResumePrompt(jump = true) }) {
                Text(vm.t("resumePromptJump", savedText))
            }
        },
        dismissButton = {
            PulseOutlinedButton(onClick = { vm.answerResumePrompt(jump = false) }) {
                ResumePromptRestartLabel(vm, remainingMs)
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
private fun ResumePromptRestartLabel(vm: AppViewModel, remainingMs: State<Long>) {
    val secondsLeft by remember {
        derivedStateOf { ((remainingMs.value + 999L) / 1000L).toInt() }
    }
    Text(vm.t("resumePromptRestart") + " (" + secondsLeft + ")")
}
