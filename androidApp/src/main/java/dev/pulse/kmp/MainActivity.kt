package dev.pulse.kmp

import android.Manifest
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.pulse.kmp.ui.AppViewModel
import dev.pulse.kmp.ui.PulseApp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()
    private var hasAudioPermission by mutableStateOf(false)

    private lateinit var deleteLauncher: ActivityResultLauncher<IntentSenderRequest>
    private lateinit var permissionLauncher: ActivityResultLauncher<String>
    private lateinit var notificationPermissionLauncher: ActivityResultLauncher<String>

    // Guards against double-launching the notification request within one process.
    private var notificationAskInFlight = false

    // Last seen POST_NOTIFICATIONS state, to detect a grant made in system settings while backgrounded.
    private var lastNotificationGranted = false

    private val permissionPrefs
        get() = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )

        hasAudioPermission = checkAudioPermission()

        deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            vm.onDeleteConsentResult(result.resultCode == RESULT_OK)
        }
        permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasAudioPermission = granted
            permissionPrefs.edit().putBoolean(KEY_AUDIO_ASKED, true).apply()
            if (granted) vm.autoScan() // docs/DECISIONS.md (g)
            // One dialog at a time (DECISIONS (t)): back-to-back launches can drop the second.
            maybeRequestNotificationPermission()
        }
        notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationAskInFlight = false
            // Write the "asked" flag HERE, in the result — writing it before launch
            // permanently blocks future auto-requests if the dialog never surfaces (DECISIONS (t)).
            permissionPrefs.edit().putBoolean(KEY_NOTIFICATION_ASKED_V2, true).apply()
            lastNotificationGranted = granted
            if (granted) {
                dev.pulse.kmp.playback.PlaybackStore.requestNotificationRefresh()
            }
        }
        lastNotificationGranted = isNotificationGranted()

        // Posted so the first frame is up before any dialog appears.
        window.decorView.post { maybeRequestPermissions() }

        lifecycleScope.launch {
            vm.deleteConsent.collectLatest { pending ->
                if (pending != null) {
                    try {
                        deleteLauncher.launch(
                            IntentSenderRequest.Builder(pending.first.intentSender).build()
                        )
                    } catch (e: IntentSender.SendIntentException) {
                        vm.onDeleteConsentResult(false)
                    }
                }
            }
        }

        setContent {
            // System-bar icons follow the app theme, not only the system
            // theme: a forced dark app on a light system (or vice versa)
            // otherwise gets invisible status-bar icons.
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = settings.darkMode ?: isSystemInDarkTheme()
            // enableEdgeToEdge on every recomposition is wasteful and can
            // flicker system bars; only re-apply when dark actually flips.
            var lastDark by remember { mutableStateOf<Boolean?>(null) }
            SideEffect {
                if (lastDark == dark) return@SideEffect
                lastDark = dark
                val style = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            PulseApp(
                vm = vm,
                hasAudioPermission = hasAudioPermission,
                requestPermission = { requestAudioPermissionOrSettings() },
            )
        }
    }

    /** Launch-time permission sequence (DECISIONS (t)): audio first, notification chained off its result. */
    private fun maybeRequestPermissions() {
        val asked = permissionPrefs.getBoolean(KEY_AUDIO_ASKED, false)
        val rationale = androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
            this, audioPermission(),
        )
        if (PermissionPolicy.shouldAutoRequestAudio(hasAudioPermission, asked, rationale)) {
            permissionLauncher.launch(audioPermission())
        } else {
            maybeRequestNotificationPermission()
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (notificationAskInFlight) return
        val asked = permissionPrefs.getBoolean(KEY_NOTIFICATION_ASKED_V2, false)
        if (PermissionPolicy.shouldAutoRequestNotification(
                Build.VERSION.SDK_INT, isNotificationGranted(), asked,
            )
        ) {
            notificationAskInFlight = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Library re-grant entry: dialog while possible, system settings after permanent denial. */
    private fun requestAudioPermissionOrSettings() {
        val asked = permissionPrefs.getBoolean(KEY_AUDIO_ASKED, false)
        val rationale = androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
            this, audioPermission(),
        )
        when (PermissionPolicy.settingsAction(asked, rationale)) {
            PermissionPolicy.SettingsAction.REQUEST_DIALOG ->
                permissionLauncher.launch(audioPermission())
            PermissionPolicy.SettingsAction.OPEN_SYSTEM_SETTINGS -> openAppSettings()
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null),
                ),
            )
        } catch (t: Throwable) { /* no settings app: ignore */ }
    }

    private fun isNotificationGranted(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStart() {
        super.onStart()
        vm.setUiForeground(true)
    }

    override fun onStop() {
        // Force-save: Android may kill the process next; the 5s throttle must not eat the position.
        try { vm.flushPlaybackProgress() } catch (t: Throwable) { /* teardown must not crash */ }
        vm.setUiForeground(false) // DECISIONS (u)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        hasAudioPermission = checkAudioPermission()
        val nowGranted = isNotificationGranted()
        if (nowGranted && !lastNotificationGranted) {
            dev.pulse.kmp.playback.PlaybackStore.requestNotificationRefresh()
        }
        lastNotificationGranted = nowGranted
        if (hasAudioPermission) vm.autoScan()
    }

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun checkAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val PREFS_NAME = "pulse"
        const val KEY_AUDIO_ASKED = "audioPermissionAsked"

        // New key on purpose: the old "notificationPermissionAsked" was set before launch,
        // so upgraders could be stuck flagged-but-never-asked. Do not reuse the old key.
        const val KEY_NOTIFICATION_ASKED_V2 = "notificationPermissionAskedV2"
    }
}
