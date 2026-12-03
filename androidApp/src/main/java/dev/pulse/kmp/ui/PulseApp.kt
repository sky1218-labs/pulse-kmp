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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.style.TextOverflow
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

sealed interface Screen {
    data object Home : Screen
    data object Player : Screen
    data object Playlists : Screen
    data object Favorites : Screen
    data class PlaylistDetail(val id: String) : Screen
    data object Scanner : Screen
    data object Settings : Screen
}

/** Screen transition: 280ms, ease-out (tokens.css --motion-medium). */
private fun <T> screenTween() = tween<T>(PulseTokens.MotionMediumMs, easing = PulseTokens.EaseOut)

/**
 * App shell: one screen at a time + the MiniPlayer floating pill above
 * the bottom. The pill is the ONLY glass surface in the app (Haze
 * backdrop blur over the scrolling content, translucent fill + specular
 * top edge, radius 20). Lists add [PulseTokens.MiniPlayerClearance]
 * bottom padding so content scrolls under it without being hidden.
 */
@Composable
fun PulseApp(
    vm: AppViewModel,
    hasAudioPermission: Boolean,
    requestPermission: () -> Unit,
) {
    val toast by vm.toast.collectAsStateWithLifecycle()
    val backStack = remember { mutableStateListOf<Screen>(Screen.Home) }
    var forward by remember { mutableStateOf(true) }
    val screen = backStack.last()
    val stateHolder = rememberSaveableStateHolder()
    val hazeState = rememberHazeState()
    // While a screen transition runs, the MiniPlayer backdrop blur is
    // suspended: Haze re-renders its RenderEffect over the sliding
    // content every frame, which was a visible jank source on page
    // switches (docs/DECISIONS.md (j)). The glass fill stays.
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

    BackHandler(enabled = backStack.size > 1) { pop() }

    val appData by vm.data.collectAsStateWithLifecycle()
    // Flutter original setting: when the app returns to the foreground
    // while music is playing, jump straight to the player page.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (appData.settings.navigateToPlayerOnResume &&
            vm.snapshot.value.playing &&
            backStack.last() != Screen.Player
        ) {
            push(Screen.Player)
        }
    }

    PulseTheme(darkTheme = appData.settings.darkMode ?: androidx.compose.foundation.isSystemInDarkTheme()) {
      // Haptics master switch (v1.0.8): one composition local feeds
      // every rememberPulseHaptics() in the tree.
      androidx.compose.runtime.CompositionLocalProvider(
          LocalPulseHapticsEnabled provides appData.settings.hapticsEnabled,
      ) {
        Surface(Modifier.fillMaxSize(), color = pulsePalette.bg) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                AnimatedContent(
                    targetState = screen,
                    modifier = Modifier.fillMaxSize().hazeSource(hazeState),
                    transitionSpec = {
                        // Full-screen destinations: no size animation
                        // (official AnimatedContent guidance — animating
                        // bounds of full-screen content causes layout
                        // thrash; NavHost disables it the same way).
                        // v1.0.2 (device video 2026-12-03): the old spec
                        // slid the outgoing screen only 1/4 width and
                        // cross-faded the Player, so both pages rendered
                        // on top of each other mid-transition. Now every
                        // screen is opaque (see the background below) and
                        // slides a FULL width: the incoming page covers
                        // the outgoing one, nothing shows through, and
                        // only transform (draw-phase) work runs — no
                        // layout/composition churn per frame.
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
                    // AnimatedContent can measure children with an unbounded
                    // height. Home and the lists use Column weight, which then
                    // crashes on the first frame. The opaque background is
                    // load-bearing: without it the outgoing screen shows
                    // through the incoming one during the slide (v1.0.2).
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
                            .clip(RoundedCornerShape(PulseTokens.RadiusPill))
                            .background(pulsePalette.elevated)
                            .padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2),
                        style = MaterialTheme.typography.bodyMedium,
                        color = pulsePalette.text,
                    )
                }
                UpdateFlowDialog(vm)
            }
        }
      }
    }
}

/**
 * Floating glass pill — height 64, margin 8, radius 20, artwork 48 (r8),
 * 2dp progress line on the bottom edge, specular top border, soft shadow.
 * Backdrop blur via Haze (the only glass surface in the app); the fill
 * uses the glass token so it stays readable if blur is unavailable
 * (old CSS @supports fallback behaviour).
 */
@Composable
private fun MiniPlayer(
    vm: AppViewModel,
    hazeState: HazeState,
    blurEnabled: Boolean,
    openPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val selected by vm.selectedTrack.collectAsStateWithLifecycle()
    val track = vm.currentTrack ?: selected ?: return
    val haptics = rememberPulseHaptics()
    val palette = pulsePalette
    val fraction = if (snapshot.durationMs > 0L) {
        (snapshot.positionMs.toFloat() / snapshot.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(PulseTokens.RadiusMini)
    // Startup hardening (1.0.0): the backdrop blur uses RenderEffect
    // (API 31+). Below that, skip Haze entirely and keep the glass-token
    // fill — same fallback the old CSS @supports rule used — so the
    // first frame never touches the unverified blur path on old devices.
    val blurModifier = if (blurEnabled && Build.VERSION.SDK_INT >= 31) {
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
            .clickable(interactionSource = interaction, indication = null) { haptics.tap(); openPlayer() },
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = PulseTokens.Space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(track.playableUri, PulseTokens.MiniPlayerArtSize.value.toInt())
            Spacer(Modifier.width(PulseTokens.Space3))
            Column(Modifier.weight(1f)) {
                Text(
                    track.displayTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.text,
                )
                Text(
                    track.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            IconButton(onClick = { haptics.tick(); vm.togglePlay() }) {
                Icon(
                    if (snapshot.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = palette.text,
                )
            }
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp),
            color = palette.sliderFill,
            trackColor = palette.sliderTrack,
        )
    }
}

/**
 * The in-app update flow, driven by the ViewModel's updateState:
 * available -> download (progress) -> system installer. No browser.
 */
@Composable
private fun UpdateFlowDialog(vm: AppViewModel) {
    val state by vm.updateState.collectAsStateWithLifecycle()
    val haptics = rememberPulseHaptics()
    val context = androidx.compose.ui.platform.LocalContext.current

    // Once downloaded, hand straight to the system installer when the
    // install permission is already granted.
    androidx.compose.runtime.LaunchedEffect(state) {
        if (state is UpdateState.Downloaded && vm.canInstallUpdates()) {
            vm.updateInstallIntent()?.let { context.startActivity(it) }
        }
    }

    when (val st = state) {
        UpdateState.Checking -> {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.resetUpdateState() },
                title = { Text(vm.t("checkForUpdates")) },
                text = { Text(vm.t("scanning")) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { haptics.tap(); vm.resetUpdateState() }) {
                        Text(vm.t("updateLater"))
                    }
                },
            )
        }
        is UpdateState.Available -> {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.resetUpdateState() },
                title = { Text(vm.t("updateAvailable")) },
                text = {
                    Column {
                        Text("Pulse v" + st.info.version)
                        val notes = st.info.notes.trim()
                        if (notes.isNotEmpty()) {
                            // Full release notes, Markdown-rendered and
                            // scrollable (v1.0.8) — previously a 600-char
                            // plain-text excerpt that cut the changelog
                            // off mid-sentence.
                            Column(
                                Modifier
                                    .padding(top = PulseTokens.Space2)
                                    .heightIn(max = 420.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                MarkdownView(notes)
                            }
                        }
                    }
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { haptics.confirm(); vm.startUpdateDownload() }) {
                        Text(vm.t("downloadUpdate"))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { haptics.tap(); vm.resetUpdateState() }) {
                        Text(vm.t("updateLater"))
                    }
                },
            )
        }
        is UpdateState.Downloading -> {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { },
                title = { Text(vm.t("updateAvailable")) },
                text = {
                    Column {
                        Text(vm.t("updateDownloading", st.percent))
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { st.percent / 100f },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            color = pulsePalette.sliderFill,
                            trackColor = pulsePalette.sliderTrack,
                        )
                    }
                },
                confirmButton = { },
            )
        }
        is UpdateState.Downloaded -> {
            if (!vm.canInstallUpdates()) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { vm.resetUpdateState() },
                    title = { Text(vm.t("updateAvailable")) },
                    text = { Text(vm.t("updateNeedsPermission")) },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            haptics.tap()
                            context.startActivity(vm.unknownSourcesIntent())
                        }) { Text(vm.t("updateOpenSettings")) }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(onClick = { vm.resetUpdateState() }) {
                            Text(vm.t("updateLater"))
                        }
                    },
                )
            }
        }
        is UpdateState.Failed -> {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.resetUpdateState() },
                title = { Text(vm.t("updateAvailable")) },
                text = { Text(st.message) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { haptics.confirm(); vm.startUpdateDownload() }) {
                        Text(vm.t("downloadUpdate"))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { haptics.tap(); vm.resetUpdateState() }) {
                        Text(vm.t("updateLater"))
                    }
                },
            )
        }
        is UpdateState.UpToDate -> {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.resetUpdateState() },
                title = { Text(vm.t("checkForUpdates")) },
                text = { Text(vm.t("updateUpToDate")) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { haptics.tap(); vm.resetUpdateState() }) {
                        Text(vm.t("close"))
                    }
                },
            )
        }
        else -> {}
    }
}
