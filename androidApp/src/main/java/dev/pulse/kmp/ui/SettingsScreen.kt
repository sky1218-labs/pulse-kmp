package dev.pulse.kmp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel, goBack: () -> Unit, goScanner: () -> Unit) {
    val haptics = rememberPulseHaptics()
    val data by vm.data.collectAsStateWithLifecycle()
    val s = data.settings
    var confirmReset by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { haptics.tap(); goBack() }) { Icon(Icons.Filled.ArrowBack, contentDescription = vm.t("back")) }
            Text(vm.t("settings"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        // Section order mirrors the Flutter original settings page:
        // Appearance / Playback / Skip / Features / Other.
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
                TextButton(
                    onClick = { haptics.tap(); vm.updateSettings { it.copy(locale = code) } },
                ) {
                    Text(
                        label,
                        fontWeight = if (s.locale == code) FontWeight.Bold else FontWeight.Normal,
                        color = if (s.locale == code) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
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
            onCommit = { v -> vm.updateSettings { it.copy(defaultVolume = v) }; vm.setVolume(v) },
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
                vm.updateSettings { it.copy(defaultPlaybackSpeed = preset) }
                vm.setSpeed(preset)
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        // Shuffle/repeat moved here from the player page (v1.0.5).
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
        SwitchRow(
            title = vm.t("autoResume"),
            desc = vm.t("autoResumeDesc"),
            on = s.autoResume,
            onToggle = { vm.updateSettings { it.copy(autoResume = !s.autoResume) } },
        )
        SwitchRow(
            title = vm.t("resumePlaybackOnTrackTap"),
            desc = vm.t("resumePlaybackOnTrackTapDesc"),
            on = s.resumePlaybackOnTrackTap,
            onToggle = { vm.updateSettings { it.copy(resumePlaybackOnTrackTap = !s.resumePlaybackOnTrackTap) } },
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
        if (s.sleepTimerFadeOutEnabled) {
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
        // Notification media controls: without the Android 13+
        // POST_NOTIFICATIONS grant the shade/lock-screen controls never
        // appear. Show live status. Tap behavior follows Android
        // guidance (DECISIONS (t)): while the system dialog can still
        // be shown, re-request it in place; after a permanent denial,
        // open the system per-app notification settings instead.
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
        // Bottom clearance for the floating MiniPlayer pill.
        Spacer(Modifier.height(PulseTokens.MiniPlayerClearance))
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(vm.t("resetSettings")) },
            text = { Text(vm.t("clearAllDataConfirm")) },
            confirmButton = { TextButton(onClick = { haptics.confirm(); vm.resetSettings(); confirmReset = false }) { Text(vm.t("confirm")) } },
            dismissButton = { TextButton(onClick = { haptics.tap(); confirmReset = false }) { Text(vm.t("cancel")) } },
        )
    }
    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(vm.t("clearAllData")) },
            text = { Text(vm.t("clearAllDataConfirm")) },
            confirmButton = { TextButton(onClick = { haptics.reject(); vm.clearAllData(); confirmClearAll = false }) { Text(vm.t("delete")) } },
            dismissButton = { TextButton(onClick = { haptics.tap(); confirmClearAll = false }) { Text(vm.t("cancel")) } },
        )
    }
}

private fun openNotificationSettings(context: android.content.Context) {
    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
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
    // The label follows the thumb from a local draft; the value commits
    // once, on release (same rule as the design spec's sliders).
    var draft by remember(title) { mutableStateOf<Float?>(null) }
    val shown = draft ?: value
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(format(shown), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PulseSlider(
            value = shown,
            onValueChange = { draft = quantize(it) },
            onValueChangeFinished = {
                draft?.let { if (it != value) onCommit(it) }
                draft = null
            },
            valueRange = range,
        )
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, on: Boolean, onToggle: () -> Unit) {
    val haptics = rememberPulseHaptics()
    Row(
        Modifier.fillMaxWidth().clickable { haptics.toggle(!on); onToggle() }.padding(horizontal = 16.dp, vertical = 10.dp),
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
    val haptics = rememberPulseHaptics()
    Row(
        Modifier.fillMaxWidth().clickable { haptics.tap(); onClick() }.padding(horizontal = 16.dp, vertical = 12.dp),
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
