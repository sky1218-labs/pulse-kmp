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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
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

    // Guards against double-launching the notification request within
    // one process (onCreate + audio-result chain + onResume).
    private var notificationAskInFlight = false

    // Last seen POST_NOTIFICATIONS state, to detect a grant that
    // happened in system settings while backgrounded (onResume).
    private var lastNotificationGranted = false

    private val permissionPrefs
        get() = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // App theme follows the system (PulseTheme), so system-bar icon
        // contrast follows it too via the auto style.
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
            // Granted → scan immediately; the user never has to tap
            // anything else to get their music (docs/DECISIONS.md (g)).
            if (granted) vm.autoScan()
            // Permissions are asked one at a time (DECISIONS (t)):
            // launching two system dialogs back-to-back in onCreate
            // can drop the second one, so the notification request
            // chains off the audio result.
            maybeRequestNotificationPermission()
        }
        notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationAskInFlight = false
            // The "asked" flag is written HERE, in the result — v1.0.5
            // wrote it before launching, so a dialog that never
            // surfaced (suppressed/dismissed) permanently blocked
            // every future auto-request (DECISIONS (t)).
            permissionPrefs.edit().putBoolean(KEY_NOTIFICATION_ASKED_V2, true).apply()
            lastNotificationGranted = granted
            if (granted) {
                // Post the media notification right away if playback
                // is already running; no app restart needed.
                dev.pulse.kmp.playback.PlaybackStore.requestNotificationRefresh()
            }
        }
        lastNotificationGranted = isNotificationGranted()

        // First open (or first open after an upgrade with something
        // still missing): ask for every needed permission right away
        // with the system dialogs, in sequence — the user must never
        // have to dig through system settings. Posted to the decor
        // view so the first frame is up before any dialog appears.
        window.decorView.post { maybeRequestPermissions() }

        // When the ViewModel produces a MediaStore delete request, hand
        // it to the system consent dialog.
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
            PulseApp(
                vm = vm,
                hasAudioPermission = hasAudioPermission,
                requestPermission = { requestAudioPermissionOrSettings() },
            )
        }
    }

    /**
     * Launch-time permission sequence (DECISIONS (t)): audio first,
     * notification chained off its result. Anything already granted
     * or permanently denied is skipped — permanently denied
     * permissions are guided from Settings instead of being
     * re-popped on every launch.
     */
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
        // Backgrounding is a force-save point: Android may kill the
        // process next, and the 5s throttle must not eat the position.
        try { vm.flushPlaybackProgress() } catch (t: Throwable) { /* teardown must not crash */ }
        // Slow the snapshot loop down while nobody sees the UI
        // (DECISIONS (u)).
        vm.setUiForeground(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        hasAudioPermission = checkAudioPermission()
        // Granted in system settings while backgrounded → post the
        // media notification now instead of waiting for a restart.
        val nowGranted = isNotificationGranted()
        if (nowGranted && !lastNotificationGranted) {
            dev.pulse.kmp.playback.PlaybackStore.requestNotificationRefresh()
        }
        lastNotificationGranted = nowGranted
        // Returning to the foreground refreshes the library from
        // MediaStore (throttled in the ViewModel).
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

        // v1.0.5 used "notificationPermissionAsked" and set it BEFORE
        // launching the dialog, so upgraders whose dialog never
        // surfaced were stuck with the flag set and were never asked
        // again. v1.0.6 deliberately uses a new key: everyone still
        // missing the permission gets exactly one auto-request.
        const val KEY_NOTIFICATION_ASKED_V2 = "notificationPermissionAskedV2"
    }
}
