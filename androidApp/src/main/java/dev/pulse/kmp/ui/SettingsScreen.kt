package dev.pulse.kmp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel, goBack: () -> Unit, goScanner: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val s by vm.settings.collectAsStateWithLifecycle()
    var confirmReset by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var confirmOffClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PulseIconButton(onClick = { goBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = vm.t("back")) }
            Text(vm.t("settings"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        SectionTitle(vm.t("appearance"))
        val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
        SwitchRow(
            title = vm.t("darkMode"),
            desc = vm.t("darkModeDesc"),
            on = s.darkMode ?: systemDark,
            onToggle = { vm.updateSettings { it.copy(darkMode = !(s.darkMode ?: systemDark)) } },
        )
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((code, label) in listOf("zh-TW" to "繁體中文", "zh-CN" to "简体中文", "en" to "English")) {
                PulseTextButton(
                    onClick = { vm.updateSettings { it.copy(locale = code) } },
                ) {
                    Text(
                        label,
                        fontWeight = if (s.locale == code) FontWeight.Bold else FontWeight.Normal,
                        color = if (s.locale == code) pulsePalette.accentLight else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        SectionTitle(vm.t("playback"))
        SettingSlider(
            title = vm.t("defaultVolume"),
            value = s.defaultVolume,
            range = 0f..1f,
            format = { "${(it * 100).toInt()}%" },
            onCommit = { v -> vm.setVolume(v); vm.commitVolume() },
        )
        Text(
            vm.t("defaultSpeed"),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        PulseSpeedChips(
            presets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
            selected = s.defaultPlaybackSpeed,
            label = { trimSpeedLabel(it) },
            onSelect = { preset ->
                vm.setSpeed(preset)
                vm.commitSpeed()
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        SwitchRow(
            title = vm.t("shuffle"),
            desc = "",
            on = s.shuffleEnabled,
            onToggle = { vm.toggleShuffle() },
        )
        ActionRow(
            icon = Icons.Filled.Repeat,
            title = vm.t("repeatMode"),
            desc = when (s.repeatMode) {
                "one" -> vm.t("repeatOne")
                "off" -> vm.t("repeatOff")
                else -> vm.t("repeatAll")
            },
            onClick = { vm.cycleRepeat() },
        )
        // Playback position: one three-way choice instead of two
        // overlapping switches (DECISIONS (as)). Default is auto —
        // the behaviour before this setting existed.
        Text(
            vm.t("playbackPosition"),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = PulseTokens.Space4, vertical = PulseTokens.Space2),
        )
        val positionMode = dev.pulse.kmp.data.ResumeLogic.PositionMode.fromStored(
            s.playbackPositionMode, s.resumePlaybackOnTrackTap,
        )
        Column(verticalArrangement = Arrangement.spacedBy(PulseTokens.Space2)) {
        for ((mode, stored, titleKey, descKey) in listOf(
            ModeOption(
                dev.pulse.kmp.data.ResumeLogic.PositionMode.OFF, "off",
                "playbackPositionOff", "playbackPositionOffDesc",
            ),
            ModeOption(
                dev.pulse.kmp.data.ResumeLogic.PositionMode.ASK, "ask",
                "playbackPositionAsk", "playbackPositionAskDesc",
            ),
            ModeOption(
                dev.pulse.kmp.data.ResumeLogic.PositionMode.AUTO, "auto",
                "playbackPositionAuto", "playbackPositionAutoDesc",
            ),
        )) {
            ModeRow(
                title = vm.t(titleKey),
                desc = vm.t(descKey),
                selected = positionMode == mode,
                onSelect = {
                    // Switching to OFF with saved positions asks first:
                    // delete them, or keep them unused (DECISIONS (ax)).
                    if (mode == dev.pulse.kmp.data.ResumeLogic.PositionMode.OFF &&
                        positionMode != mode && vm.hasSavedPositions()
                    ) {
                        confirmOffClear = true
                    } else {
                        vm.updateSettings { it.copy(playbackPositionMode = stored) }
                    }
                },
            )
        }
        }
        SwitchRow(
            title = vm.t("autoResume"),
            desc = vm.t("autoResumeDesc"),
            on = s.autoResume,
            onToggle = { vm.updateSettings { it.copy(autoResume = !s.autoResume) } },
        )
        SwitchRow(
            title = vm.t("navigateToPlayerOnResume"),
            desc = vm.t("navigateToPlayerOnResumeDesc"),
            on = s.navigateToPlayerOnResume,
            onToggle = { vm.updateSettings { it.copy(navigateToPlayerOnResume = !s.navigateToPlayerOnResume) } },
        )

        SectionTitle(vm.t("skipSettings"))
        SettingSlider(
            title = vm.t("skipForward"),
            value = s.skipForwardSeconds.toFloat(),
            range = 5f..60f,
            format = { vm.t("seconds", it.toInt()) },
            quantize = { Math.round(it / 5f) * 5f },
            onCommit = { v -> vm.updateSettings { it.copy(skipForwardSeconds = v.toInt()) } },
        )
        SettingSlider(
            title = vm.t("skipBackward"),
            value = s.skipBackwardSeconds.toFloat(),
            range = 5f..60f,
            format = { vm.t("seconds", it.toInt()) },
            quantize = { Math.round(it / 5f) * 5f },
            onCommit = { v -> vm.updateSettings { it.copy(skipBackwardSeconds = v.toInt()) } },
        )

        SectionTitle(vm.t("features"))
        SwitchRow(
            title = vm.t("haptics"),
            desc = vm.t("hapticsDesc"),
            on = s.hapticsEnabled,
            onToggle = {
                if (!s.hapticsEnabled) haptics.perform(HapticKind.CONFIRM, force = true)
                vm.updateSettings { it.copy(hapticsEnabled = !s.hapticsEnabled) }
            },
        )
        SwitchRow(
            title = vm.t("sleepFade"),
            desc = vm.t("sleepFadeDesc"),
            on = s.sleepTimerFadeOutEnabled,
            onToggle = { vm.updateSettings { it.copy(sleepTimerFadeOutEnabled = !s.sleepTimerFadeOutEnabled) } },
        )
        AnimatedVisibility(visible = s.sleepTimerFadeOutEnabled) {
            SettingSlider(
                title = vm.t("sleepFadeSeconds"),
                value = s.sleepTimerFadeOutSeconds.toFloat(),
                range = 0f..30f,
                format = { vm.t("seconds", it.toInt()) },
                quantize = { it.toInt().toFloat() },
                onCommit = { v -> vm.updateSettings { it.copy(sleepTimerFadeOutSeconds = v.toInt()) } },
            )
        }
        SwitchRow(
            title = vm.t("autoUpdate"),
            desc = vm.t("autoUpdateDesc"),
            on = s.autoUpdateEnabled,
            onToggle = { vm.updateSettings { it.copy(autoUpdateEnabled = !s.autoUpdateEnabled) } },
        )
        ActionRow(
            icon = Icons.Filled.Refresh,
            title = vm.t("checkForUpdates"),
            desc = vm.t("autoUpdateDesc"),
            onClick = { vm.checkForUpdateNow() },
        )
        ActionRow(icon = Icons.Filled.Refresh, title = vm.t("scanMusic"), desc = vm.t("autoScanDesc"), onClick = goScanner)

        SectionTitle(vm.t("other"))
        // Without POST_NOTIFICATIONS (API 33+) shade/lock-screen controls never appear; tap follows DECISIONS (t).
        val context = androidx.compose.ui.platform.LocalContext.current
        var notificationsGranted by remember { mutableStateOf(areNotificationsGranted(context)) }
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    notificationsGranted = areNotificationsGranted(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val notificationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
        ) { granted ->
            context.getSharedPreferences(
                dev.pulse.kmp.MainActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE,
            ).edit().putBoolean(dev.pulse.kmp.MainActivity.KEY_NOTIFICATION_ASKED_V2, true).apply()
            notificationsGranted = granted
            if (granted) {
                dev.pulse.kmp.playback.PlaybackStore.requestNotificationRefresh()
            }
        }
        ActionRow(
            icon = Icons.Filled.Notifications,
            title = vm.t("notificationControls"),
            desc = vm.t("notificationControlsDesc") + " · " +
                if (notificationsGranted) vm.t("notificationGranted") else vm.t("notificationDenied"),
            onClick = {
                if (notificationsGranted) {
                    openNotificationSettings(context)
                } else {
                    val activity = context as? android.app.Activity
                    val asked = context.getSharedPreferences(
                        dev.pulse.kmp.MainActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE,
                    ).getBoolean(dev.pulse.kmp.MainActivity.KEY_NOTIFICATION_ASKED_V2, false)
                    val rationale = activity != null &&
                        androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
                            activity, android.Manifest.permission.POST_NOTIFICATIONS,
                        )
                    when (dev.pulse.kmp.PermissionPolicy.settingsAction(asked, rationale)) {
                        dev.pulse.kmp.PermissionPolicy.SettingsAction.REQUEST_DIALOG ->
                            notificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        dev.pulse.kmp.PermissionPolicy.SettingsAction.OPEN_SYSTEM_SETTINGS ->
                            openNotificationSettings(context)
                    }
                }
            },
        )
        ActionRow(icon = Icons.Filled.Replay, title = vm.t("resetSettings"), desc = "", onClick = { confirmReset = true })
        ActionRow(icon = Icons.Filled.Delete, title = vm.t("clearAllData"), desc = "", danger = true, onClick = { confirmClearAll = true })

        Spacer(Modifier.height(24.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Pulse", style = MaterialTheme.typography.titleMedium)
            Text("${vm.t("version")} ${UpdateChecker.CURRENT_VERSION}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(PulseTokens.MiniPlayerClearance))
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { haptics.tap(); confirmReset = false },
            title = { Text(vm.t("resetSettings")) },
            text = { Text(vm.t("resetSettingsConfirm")) },
            confirmButton = { PulseTextButton(kind = HapticKind.CONFIRM, onClick = { vm.resetSettings(); confirmReset = false }) { Text(vm.t("confirm")) } },
            dismissButton = { PulseTextButton(onClick = { confirmReset = false }) { Text(vm.t("cancel")) } },
        )
    }
    if (confirmOffClear) {
        // Yes deletes saved positions; No keeps them (unused while OFF).
        // Either way the mode switches to OFF; dismiss cancels the switch.
        AlertDialog(
            onDismissRequest = { haptics.tap(); confirmOffClear = false },
            title = { Text(vm.t("playbackPositionOffClearTitle")) },
            text = { Text(vm.t("playbackPositionOffClearBody")) },
            confirmButton = {
                PulseTextButton(kind = HapticKind.REJECT, onClick = {
                    vm.clearSavedPositions()
                    vm.updateSettings { it.copy(playbackPositionMode = "off") }
                    confirmOffClear = false
                }) { Text(vm.t("delete")) }
            },
            dismissButton = {
                PulseTextButton(onClick = {
                    vm.updateSettings { it.copy(playbackPositionMode = "off") }
                    confirmOffClear = false
                }) { Text(vm.t("keep")) }
            },
        )
    }
    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { haptics.tap(); confirmClearAll = false },
            title = { Text(vm.t("clearAllData")) },
            text = { Text(vm.t("clearAllDataConfirm")) },
            confirmButton = { PulseTextButton(kind = HapticKind.REJECT, onClick = { vm.clearAllData(); confirmClearAll = false }) { Text(vm.t("delete")) } },
            dismissButton = { PulseTextButton(onClick = { confirmClearAll = false }) { Text(vm.t("cancel")) } },
        )
    }
}

private fun openNotificationSettings(context: android.content.Context) {
    // ACTION_APP_NOTIFICATION_SETTINGS exists only on API 26+; older
    // devices go to the app-details page, where the same toggles live.
    val intent = if (android.os.Build.VERSION.SDK_INT >= 26) {
        android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        android.content.Intent(
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.parse("package:" + context.packageName),
        )
    }
    try { context.startActivity(intent) } catch (t: Throwable) { /* no settings app: ignore */ }
}

/** POST_NOTIFICATIONS is a runtime permission only on API 33+; before that it is always on. */
private fun areNotificationsGranted(context: android.content.Context): Boolean {
    if (android.os.Build.VERSION.SDK_INT < 33) return true
    return androidx.core.content.ContextCompat.checkSelfPermission(
        context, android.Manifest.permission.POST_NOTIFICATIONS,
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = pulsePalette.textSecondary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun SettingSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    quantize: (Float) -> Float = { it },
    onCommit: (Float) -> Unit,
) {
    // Local draft while dragging; commit once on release. Keep the draft
    // until the committed value flows back, or the thumb bounces for a frame.
    val draftState = remember(title) { mutableStateOf<Float?>(null) }
    var draft by draftState
    var draftCommitted by remember(title) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(value, draft, draftCommitted) {
        val pending = draft
        if (pending != null) {
            if (pending == value) {
                draft = null; draftCommitted = false
            } else if (draftCommitted) {
                // Committed value should flow back almost immediately; if
                // it never does, drop the draft instead of masking reality.
                kotlinx.coroutines.delay(600L)
                if (draftState.value == pending) draft = null
            }
        }
    }
    // Accessibility setProgress fires change+finished in one call, before
    // recomposition can refresh the finished lambda's captured draft.
    val valueState = androidx.compose.runtime.rememberUpdatedState(value)
    val shown = draft ?: value
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(format(shown), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PulseSlider(
            value = shown,
            onValueChange = { draftCommitted = false; draft = quantize(it) },
            onValueChangeFinished = {
                val committed = draftState.value
                if (committed != null && committed != valueState.value) {
                    draftCommitted = true
                    onCommit(committed)
                } else {
                    draft = null; draftCommitted = false
                }
            },
            onValueChangeCancelled = { draft = null; draftCommitted = false },
            valueRange = range,
            contentDescription = title,
        )
    }
}

private data class ModeOption(
    val mode: dev.pulse.kmp.data.ResumeLogic.PositionMode,
    val stored: String,
    val titleKey: String,
    val descKey: String,
)

/** One radio option of the playback-position three-way choice. */
@Composable
private fun ModeRow(title: String, desc: String, selected: Boolean, onSelect: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PulseTokens.Space2)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .background(if (selected) pulsePalette.interactive else Color.Transparent)
            .border(
                1.dp,
                if (selected) PulseTokens.Accent else pulsePalette.border,
                RoundedCornerShape(PulseTokens.Radius2),
            )
            .semantics(mergeDescendants = true) {
                role = Role.RadioButton
                this.selected = selected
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
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = PulseTokens.Space1),
            )
        }
        if (selected) {
            Spacer(Modifier.width(PulseTokens.Space2))
            Icon(Icons.Filled.Check, contentDescription = null, tint = PulseTokens.Accent)
        }
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, on: Boolean, onToggle: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .semantics(mergeDescendants = true) {
                toggleableState = if (on) ToggleableState.On else ToggleableState.Off
            }
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(
                kind = HapticPolicy.toggleKind(!on),
                interactionSource = interaction,
                indication = null,
                role = Role.Switch,
            ) { onToggle() }
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (desc.isNotBlank()) {
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        PulseSwitch(checked = on, onCheckedChange = { onToggle() })
    }
}

@Composable
private fun ActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    desc: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(PulseTokens.Radius2))
            .semantics(mergeDescendants = true) {}
            .pressScale(interaction, pressedScale = 0.99f)
            .pulseClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
            ) { onClick() }
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (desc.isNotBlank()) {
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun trimSpeedLabel(s: Float): String =
    if (s == s.toLong().toFloat()) s.toLong().toString() + ".0" else s.toString()
