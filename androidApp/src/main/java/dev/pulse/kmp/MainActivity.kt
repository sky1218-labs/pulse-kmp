package dev.pulse.kmp

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.pulse.kmp.agent.DebugControlSeam
import dev.pulse.kmp.data.Track
import dev.pulse.kmp.playback.PlaybackStore
import dev.pulse.kmp.ui.AppViewModel
import dev.pulse.kmp.ui.PulseApp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()
    private var hasAudioPermission by mutableStateOf(false)

    private lateinit var deleteLauncher: ActivityResultLauncher<IntentSenderRequest>
    private lateinit var permissionLauncher: ActivityResultLauncher<String>
    private lateinit var notificationPermissionLauncher: ActivityResultLauncher<String>

    private var isNotificationRequestInFlight = false
    private var isAudioRequestInFlight = false

    // Detects a notification grant made in system settings while backgrounded.
    private var wasNotificationGranted = false

    private val permissionPreferences
        get() = getSharedPreferences(PERMISSION_PREFS_NAME, MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugControlSeam.viewModel = viewModel
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
            ),
        )

        hasAudioPermission = checkAudioPermission()
        isAudioRequestInFlight =
            savedInstanceState?.getBoolean(KEY_AUDIO_REQUEST_IN_FLIGHT, false) ?: false

        deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            viewModel.onDeleteConsentResult(result.resultCode == RESULT_OK)
        }
        permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            isAudioRequestInFlight = false
            hasAudioPermission = isGranted
            permissionPreferences.edit().putBoolean(KEY_AUDIO_ASKED, true).apply()
            if (isGranted) viewModel.autoScan() // DECISIONS (g)
            // One dialog at a time: back-to-back launches can drop the second (DECISIONS (t)).
            maybeRequestNotificationPermission()
        }
        notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            isNotificationRequestInFlight = false
            // Write "asked" in the result, not before launch: a dialog that never
            // surfaces would otherwise block all future auto-requests (DECISIONS (t)).
            permissionPreferences.edit().putBoolean(KEY_NOTIFICATION_ASKED, true).apply()
            wasNotificationGranted = isGranted
            if (isGranted) {
                PlaybackStore.requestNotificationRefresh()
            }
        }
        wasNotificationGranted = isNotificationGranted()

        // Posted so the first frame is up before any dialog appears.
        window.decorView.post { maybeRequestPermissions() }

        lifecycleScope.launch {
            viewModel.deleteConsent.collectLatest { pending ->
                if (pending == null) {
                    launchedDeleteConsent = null
                } else if (pending !== launchedDeleteConsent) {
                    // Rotation re-emits the same pending consent from the
                    // surviving ViewModel; launching it again stacks a
                    // second system dialog over the first.
                    launchedDeleteConsent = pending
                    try {
                        deleteLauncher.launch(
                            IntentSenderRequest.Builder(pending.first.intentSender).build()
                        )
                    } catch (ignored: IntentSender.SendIntentException) {
                        launchedDeleteConsent = null
                        viewModel.onDeleteConsentResult(false)
                    }
                }
            }
        }

        setContent {
            // System-bar icons follow the app theme, or a forced dark/light
            // app on the opposite system theme gets invisible icons.
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val isDarkTheme = settings.darkMode ?: isSystemInDarkTheme()
            // Re-applying edge-to-edge every recomposition can flicker the bars.
            var lastAppliedDarkTheme by remember { mutableStateOf<Boolean?>(null) }
            SideEffect {
                if (lastAppliedDarkTheme == isDarkTheme) return@SideEffect
                lastAppliedDarkTheme = isDarkTheme
                val style = if (isDarkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            PulseApp(
                viewModel = viewModel,
                hasAudioPermission = hasAudioPermission,
                onRequestPermission = { requestAudioPermissionOrSettings() },
            )
        }
    }

    // Audio first, notification chained off its result (DECISIONS (t)).
    private fun maybeRequestPermissions() {
        val hasAskedAudio = permissionPreferences.getBoolean(KEY_AUDIO_ASKED, false)
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
            this, audioPermission(),
        )
        if (PermissionPolicy.shouldAutoRequestAudio(hasAudioPermission, hasAskedAudio, shouldShowRationale)) {
            launchAudioPermissionRequest()
        } else {
            maybeRequestNotificationPermission()
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (isNotificationRequestInFlight) return
        val hasAskedNotification =
            permissionPreferences.getBoolean(KEY_NOTIFICATION_ASKED, false)
        if (PermissionPolicy.shouldAutoRequestNotification(
                Build.VERSION.SDK_INT, isNotificationGranted(), hasAskedNotification,
            )
        ) {
            isNotificationRequestInFlight = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Dialog while still possible; system settings after permanent denial.
    private fun requestAudioPermissionOrSettings() {
        val hasAskedAudio = permissionPreferences.getBoolean(KEY_AUDIO_ASKED, false)
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
            this, audioPermission(),
        )
        when (PermissionPolicy.settingsAction(hasAskedAudio, shouldShowRationale)) {
            PermissionPolicy.SettingsAction.REQUEST_DIALOG -> launchAudioPermissionRequest()
            PermissionPolicy.SettingsAction.OPEN_SYSTEM_SETTINGS -> openAppSettings()
        }
    }

    private fun launchAudioPermissionRequest() {
        if (isAudioRequestInFlight) return
        isAudioRequestInFlight = true
        permissionLauncher.launch(audioPermission())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_AUDIO_REQUEST_IN_FLIGHT, isAudioRequestInFlight)
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ),
            )
        } catch (ignored: Throwable) {
            // No settings app available.
        }
    }

    private fun isNotificationGranted(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStart() {
        super.onStart()
        viewModel.setUiForeground(true)
    }

    override fun onStop() {
        // Force-save: the process may be killed next, past the position throttle.
        try {
            viewModel.flushPlaybackProgress()
        } catch (ignored: Throwable) {
            // Teardown must not crash.
        }
        viewModel.setUiForeground(false) // DECISIONS (u)
        super.onStop()
    }

    override fun onDestroy() {
        // Only clear our own registration; a recreated activity may have
        // already registered its ViewModel.
        if (DebugControlSeam.viewModel === viewModel) {
            DebugControlSeam.viewModel = null
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        hasAudioPermission = checkAudioPermission()
        val isNotificationGrantedNow = isNotificationGranted()
        if (isNotificationGrantedNow && !wasNotificationGranted) {
            PlaybackStore.requestNotificationRefresh()
        }
        wasNotificationGranted = isNotificationGrantedNow
        if (hasAudioPermission) viewModel.autoScan()
    }

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun checkAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val PERMISSION_PREFS_NAME = "pulse"
        private const val KEY_AUDIO_ASKED = "audioPermissionAsked"
        private const val KEY_AUDIO_REQUEST_IN_FLIGHT = "audioRequestInFlight"

        // Process-local, survives rotation with the ViewModel's pending
        // consent; cleared when the pending value clears.
        private var launchedDeleteConsent: Pair<PendingIntent, Track>? = null

        // Do not reuse the old key: it was set before launch, leaving some
        // upgraders flagged-but-never-asked.
        const val KEY_NOTIFICATION_ASKED = "notificationPermissionAskedV2"
    }
}
