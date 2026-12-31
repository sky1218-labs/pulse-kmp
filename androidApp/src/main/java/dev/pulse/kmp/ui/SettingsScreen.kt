package dev.pulse.kmp.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.kmp.MainActivity
import dev.pulse.kmp.PermissionPolicy
import dev.pulse.kmp.data.ResumeLogic
import dev.pulse.kmp.playback.PlaybackStore
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen(viewModel: AppViewModel, onNavigateBack: () -> Unit, onNavigateToScanner: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var isResetConfirmationVisible by remember { mutableStateOf(false) }
    var isClearAllConfirmationVisible by remember { mutableStateOf(false) }
    var isOffClearConfirmationVisible by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(PulseTokens.Space2), verticalAlignment = Alignment.CenterVertically) {
            PulseIconButton(onClick = { onNavigateBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = viewModel.translate("back")) }
            Text(viewModel.translate("settings"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        SettingsSectionTitle(viewModel.translate("appearance"))
        val isSystemDarkTheme = isSystemInDarkTheme()
        SwitchRow(
            title = viewModel.translate("darkMode"),
            testTag = "settings_dark_mode",
            description = viewModel.translate("darkModeDesc"),
            isChecked = settings.darkMode ?: isSystemDarkTheme,
            onToggle = { viewModel.updateSettings { it.copy(darkMode = !(it.darkMode ?: isSystemDarkTheme)) } },
        )
        Row(Modifier.padding(horizontal = PulseTokens.Space4), horizontalArrangement = Arrangement.spacedBy(PulseTokens.Space2)) {
            for ((code, label) in listOf("zh-TW" to "繁體中文", "zh-CN" to "简体中文", "en" to "English")) {
                PulseTextButton(
                    onClick = { viewModel.updateSettings { it.copy(locale = code) } },
                ) {
                    Text(
                        label,
                        fontWeight = if (settings.locale == code) FontWeight.Bold else FontWeight.Normal,
                        color = if (settings.locale == code) pulsePalette.accentLight else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        SettingsSectionTitle(viewModel.translate("playback"))
        SettingsSlider(
            title = viewModel.translate("defaultVolume"),
            value = settings.defaultVolume,
            range = 0f..1f,
            format = { "${(it * 100).toInt()}%" },
            onCommit = { v -> viewModel.setVolume(v); viewModel.commitVolume() },
        )
        Text(
            viewModel.translate("defaultSpeed"),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = PulseTokens.Space4, vertical = 6.dp),
        )
        PulseSpeedChips(
            presets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
            selected = settings.defaultPlaybackSpeed,
            label = { formatSpeedLabel(it) },
            onSelect = { preset ->
                viewModel.setSpeed(preset)
                viewModel.commitSpeed()
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space4),
        )
        SwitchRow(
            title = viewModel.translate("shuffle"),
            testTag = "settings_shuffle",
            description = "",
            isChecked = settings.shuffleEnabled,
            onToggle = { viewModel.toggleShuffle() },
        )
        ActionRow(
            icon = Icons.Filled.Repeat,
            title = viewModel.translate("repeatMode"),
            testTag = "settings_repeat",
            description = when (settings.repeatMode) {
                "one" -> viewModel.translate("repeatOne")
                "off" -> viewModel.translate("repeatOff")
                else -> viewModel.translate("repeatAll")
            },
            onClick = { viewModel.cycleRepeat() },
        )
        // One three-way choice, not overlapping switches (DECISIONS (as)); default is auto.
        Text(
            viewModel.translate("playbackPosition"),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2),
        )
        val positionMode = ResumeLogic.PositionMode.fromStored(
            settings.playbackPositionMode, settings.resumePlaybackOnTrackTap,
        )
        Column(verticalArrangement = Arrangement.spacedBy(PulseTokens.Space2)) {
        for ((mode, stored, titleKey, descKey) in listOf(
            PositionModeOption(
                ResumeLogic.PositionMode.OFF, "off",
                "playbackPositionOff", "playbackPositionOffDesc",
            ),
            PositionModeOption(
                ResumeLogic.PositionMode.ASK, "ask",
                "playbackPositionAsk", "playbackPositionAskDesc",
            ),
            PositionModeOption(
                ResumeLogic.PositionMode.AUTO, "auto",
                "playbackPositionAuto", "playbackPositionAutoDesc",
            ),
        )) {
            PositionModeRow(
                title = viewModel.translate(titleKey),
                description = viewModel.translate(descKey),
                isSelected = positionMode == mode,
                onSelect = {
                    // Switching to OFF asks about saved positions first (DECISIONS (ax)).
                    if (mode == ResumeLogic.PositionMode.OFF &&
                        positionMode != mode && viewModel.hasSavedPositions()
                    ) {
                        isOffClearConfirmationVisible = true
                    } else {
                        viewModel.updateSettings { it.copy(playbackPositionMode = stored) }
                    }
                },
            )
        }
        }
        SwitchRow(
            title = viewModel.translate("autoResume"),
            testTag = "settings_auto_resume",
            description = viewModel.translate("autoResumeDesc"),
            isChecked = settings.autoResume,
            onToggle = { viewModel.updateSettings { it.copy(autoResume = !it.autoResume) } },
        )
        SwitchRow(
            title = viewModel.translate("navigateToPlayerOnResume"),
            description = viewModel.translate("navigateToPlayerOnResumeDesc"),
            isChecked = settings.navigateToPlayerOnResume,
            onToggle = { viewModel.updateSettings { it.copy(navigateToPlayerOnResume = !it.navigateToPlayerOnResume) } },
        )

        SettingsSectionTitle(viewModel.translate("skipSettings"))
        SettingsSlider(
            title = viewModel.translate("skipForward"),
            value = settings.skipForwardSeconds.toFloat(),
            range = 5f..60f,
            format = { viewModel.translate("seconds", it.toInt()) },
            quantize = { Math.round(it / 5f) * 5f },
            onCommit = { v -> viewModel.updateSettings { it.copy(skipForwardSeconds = v.toInt()) } },
        )
        SettingsSlider(
            title = viewModel.translate("skipBackward"),
            value = settings.skipBackwardSeconds.toFloat(),
            range = 5f..60f,
            format = { viewModel.translate("seconds", it.toInt()) },
            quantize = { Math.round(it / 5f) * 5f },
            onCommit = { v -> viewModel.updateSettings { it.copy(skipBackwardSeconds = v.toInt()) } },
        )

        SettingsSectionTitle(viewModel.translate("features"))
        SwitchRow(
            title = viewModel.translate("haptics"),
            testTag = "settings_haptics",
            description = viewModel.translate("hapticsDesc"),
            isChecked = settings.hapticsEnabled,
            onToggle = {
                viewModel.updateSettings {
                    if (!it.hapticsEnabled) haptics.perform(HapticKind.CONFIRM, force = true)
                    it.copy(hapticsEnabled = !it.hapticsEnabled)
                }
            },
        )
        SwitchRow(
            title = viewModel.translate("sleepFade"),
            testTag = "settings_sleep_fade",
            description = viewModel.translate("sleepFadeDesc"),
            isChecked = settings.sleepTimerFadeOutEnabled,
            onToggle = { viewModel.updateSettings { it.copy(sleepTimerFadeOutEnabled = !it.sleepTimerFadeOutEnabled) } },
        )
        AnimatedVisibility(visible = settings.sleepTimerFadeOutEnabled) {
            SettingsSlider(
                title = viewModel.translate("sleepFadeSeconds"),
                value = settings.sleepTimerFadeOutSeconds.toFloat(),
                range = 0f..30f,
                format = { viewModel.translate("seconds", it.toInt()) },
                quantize = { it.toInt().toFloat() },
                onCommit = { v -> viewModel.updateSettings { it.copy(sleepTimerFadeOutSeconds = v.toInt()) } },
            )
        }
        SwitchRow(
            title = viewModel.translate("autoUpdate"),
            testTag = "settings_auto_update",
            description = viewModel.translate("autoUpdateDesc"),
            isChecked = settings.autoUpdateEnabled,
            onToggle = { viewModel.updateSettings { it.copy(autoUpdateEnabled = !it.autoUpdateEnabled) } },
        )
        ActionRow(
            icon = Icons.Filled.Refresh,
            title = viewModel.translate("checkForUpdates"),
            description = viewModel.translate("autoUpdateDesc"),
            onClick = { viewModel.checkForUpdateNow() },
        )
        ActionRow(icon = Icons.Filled.Refresh, title = viewModel.translate("scanMusic"), description = viewModel.translate("autoScanDesc"), onClick = onNavigateToScanner)

        SettingsSectionTitle(viewModel.translate("other"))
        // Without POST_NOTIFICATIONS (API 33+) shade controls never appear (DECISIONS (t)).
        val context = LocalContext.current
        var hasNotificationPermission by remember { mutableStateOf(areNotificationsGranted(context)) }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    hasNotificationPermission = areNotificationsGranted(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val notificationLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { isGranted ->
            context.getSharedPreferences(
                MainActivity.PERMISSION_PREFS_NAME, Context.MODE_PRIVATE,
            ).edit().putBoolean(MainActivity.KEY_NOTIFICATION_ASKED, true).apply()
            hasNotificationPermission = isGranted
            if (isGranted) {
                PlaybackStore.requestNotificationRefresh()
            }
        }
        ActionRow(
            icon = Icons.Filled.Notifications,
            title = viewModel.translate("notificationControls"),
            description = viewModel.translate("notificationControlsDesc") + " · " +
                if (hasNotificationPermission) viewModel.translate("notificationGranted") else viewModel.translate("notificationDenied"),
            onClick = {
                if (hasNotificationPermission) {
                    openNotificationSettings(context)
                } else {
                    val activity = context as? Activity
                    val hasAskedForPermission = context.getSharedPreferences(
                        MainActivity.PERMISSION_PREFS_NAME, Context.MODE_PRIVATE,
                    ).getBoolean(MainActivity.KEY_NOTIFICATION_ASKED, false)
                    val shouldShowRationale = activity != null &&
                        ActivityCompat.shouldShowRequestPermissionRationale(
                            activity, Manifest.permission.POST_NOTIFICATIONS,
                        )
                    when (PermissionPolicy.settingsAction(hasAskedForPermission, shouldShowRationale)) {
                        PermissionPolicy.SettingsAction.REQUEST_DIALOG ->
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        PermissionPolicy.SettingsAction.OPEN_SYSTEM_SETTINGS ->
                            openNotificationSettings(context)
                    }
                }
            },
        )
        ActionRow(icon = Icons.Filled.Replay, title = viewModel.translate("resetSettings"), description = "", onClick = { isResetConfirmationVisible = true })
        ActionRow(icon = Icons.Filled.Delete, title = viewModel.translate("clearAllData"), description = "", isDanger = true, onClick = { isClearAllConfirmationVisible = true })

        Spacer(Modifier.height(PulseTokens.Space5))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Pulse", style = MaterialTheme.typography.titleMedium)
            Text("${viewModel.translate("version")} ${UpdateChecker.CURRENT_VERSION}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(PulseTokens.MiniPlayerClearance))
    }

    if (isResetConfirmationVisible) {
        SettingsConfirmDialog(
            viewModel = viewModel,
            title = viewModel.translate("resetSettings"),
            text = viewModel.translate("resetSettingsConfirm"),
            confirmLabel = viewModel.translate("confirm"),
            confirmKind = HapticKind.CONFIRM,
            onConfirm = { viewModel.resetSettings(); isResetConfirmationVisible = false },
            onDismiss = { isResetConfirmationVisible = false },
        )
    }
    if (isOffClearConfirmationVisible) {
        // Delete or keep saved positions; either way OFF applies, dismiss cancels.
        SettingsConfirmDialog(
            viewModel = viewModel,
            title = viewModel.translate("playbackPositionOffClearTitle"),
            text = viewModel.translate("playbackPositionOffClearBody"),
            confirmLabel = viewModel.translate("delete"),
            confirmKind = HapticKind.REJECT,
            dismissLabel = viewModel.translate("keep"),
            onConfirm = {
                viewModel.clearSavedPositions()
                viewModel.updateSettings { it.copy(playbackPositionMode = "off") }
                isOffClearConfirmationVisible = false
            },
            onDismiss = {
                viewModel.updateSettings { it.copy(playbackPositionMode = "off") }
                isOffClearConfirmationVisible = false
            },
            onOutsideDismiss = { isOffClearConfirmationVisible = false },
        )
    }
    if (isClearAllConfirmationVisible) {
        SettingsConfirmDialog(
            viewModel = viewModel,
            title = viewModel.translate("clearAllData"),
            text = viewModel.translate("clearAllDataConfirm"),
            confirmLabel = viewModel.translate("delete"),
            confirmKind = HapticKind.REJECT,
            onConfirm = { viewModel.clearAllData(); isClearAllConfirmationVisible = false },
            onDismiss = { isClearAllConfirmationVisible = false },
        )
    }
}

private fun openNotificationSettings(context: Context) {
    // The notification-settings action exists only on API 26+; older devices use app details.
    val intent = if (Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + context.packageName),
        )
    }
    try { context.startActivity(intent) } catch (ignored: Throwable) { /* no settings app */ }
}

/** POST_NOTIFICATIONS is a runtime permission only on API 33+; before that it is always on. */
private fun areNotificationsGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) return true
    return ContextCompat.checkSelfPermission(
        context, Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = pulsePalette.textSecondary,
        modifier = Modifier.padding(start = PulseTokens.Space4, top = 20.dp, bottom = PulseTokens.Space2),
    )
}

@Composable
private fun SettingsSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    quantize: (Float) -> Float = { it },
    onCommit: (Float) -> Unit,
) {
    // Draft while dragging, commit on release; keep it until the value flows back.
    val draftValueState = remember(title) { mutableStateOf<Float?>(null) }
    var draftValue by draftValueState
    var isDraftCommitted by remember(title) { mutableStateOf(false) }
    LaunchedEffect(value, draftValue, isDraftCommitted) {
        val pendingValue = draftValue
        if (pendingValue != null) {
            if (pendingValue == value) {
                draftValue = null; isDraftCommitted = false
            } else if (isDraftCommitted) {
                // A committed value that never flows back must not mask reality.
                delay(DRAFT_SETTLE_TIMEOUT_MS)
                if (draftValueState.value == pendingValue) draftValue = null
            }
        }
    }
    // Accessibility setProgress fires change+finished before recomposition refreshes captures.
    val valueState = rememberUpdatedState(value)
    val displayedValue = draftValue ?: value
    Column(Modifier.fillMaxWidth().padding(horizontal = PulseTokens.Space4, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(format(displayedValue), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PulseSlider(
            value = displayedValue,
            onValueChange = { isDraftCommitted = false; draftValue = quantize(it) },
            onValueChangeFinished = {
                val committedValue = draftValueState.value
                if (committedValue != null && committedValue != valueState.value) {
                    isDraftCommitted = true
                    onCommit(committedValue)
                } else {
                    draftValue = null; isDraftCommitted = false
                }
            },
            onValueChangeCancelled = { draftValue = null; isDraftCommitted = false },
            valueRange = range,
            contentDescription = title,
        )
    }
}

private data class PositionModeOption(
    val mode: ResumeLogic.PositionMode,
    val stored: String,
    val titleKey: String,
    val descKey: String,
)

@Composable
private fun PositionModeRow(title: String, description: String, isSelected: Boolean, onSelect: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PulseTokens.Space2)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .background(if (isSelected) pulsePalette.interactive else Color.Transparent)
            .border(
                1.dp,
                if (isSelected) PulseTokens.Accent else pulsePalette.border,
                RoundedCornerShape(PulseTokens.Radius2),
            )
            .semantics(mergeDescendants = true) {
                role = Role.RadioButton
                this.selected = isSelected
            }
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
            ) { onSelect() }
            .padding(horizontal = PulseTokens.Space3, vertical = PulseTokens.Space4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = PulseTokens.Space1),
            )
        }
        if (isSelected) {
            Spacer(Modifier.width(PulseTokens.Space2))
            Icon(Icons.Filled.Check, contentDescription = null, tint = PulseTokens.Accent)
        }
    }
}

@Composable
private fun SwitchRow(title: String, description: String, isChecked: Boolean, testTag: String? = null, onToggle: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PulseTokens.Space2)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .semantics(mergeDescendants = true) {
                toggleableState = if (isChecked) ToggleableState.On else ToggleableState.Off
            }
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(
                kind = HapticPolicy.kindForToggleState(!isChecked),
                interactionSource = interaction,
                indication = null,
                role = Role.Switch,
            ) { onToggle() }
            .padding(horizontal = PulseTokens.Space2, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description.isNotBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Display only: the row owns the toggle, so a tap cannot fire twice.
        PulseSwitch(checked = isChecked, onCheckedChange = null)
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    description: String,
    isDanger: Boolean = false,
    testTag: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PulseTokens.Space2)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .semantics(mergeDescendants = true) {}
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
            ) { onClick() }
            .padding(horizontal = PulseTokens.Space2, vertical = PulseTokens.Space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = PulseTokens.Space3)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (description.isNotBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


private const val DRAFT_SETTLE_TIMEOUT_MS = 600L

@Composable
private fun SettingsConfirmDialog(
    viewModel: AppViewModel,
    title: String,
    text: String,
    confirmLabel: String,
    confirmKind: HapticKind,
    dismissLabel: String = viewModel.translate("cancel"),
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onOutsideDismiss: () -> Unit = onDismiss,
) {
    val haptics = rememberPulseHaptics()
    AlertDialog(
        onDismissRequest = { haptics.tap(); onOutsideDismiss() },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            PulseTextButton(kind = confirmKind, onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = { PulseTextButton(onClick = onDismiss) { Text(dismissLabel) } },
    )
}
