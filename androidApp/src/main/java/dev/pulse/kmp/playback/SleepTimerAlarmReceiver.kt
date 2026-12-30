package dev.pulse.kmp.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

// Sleep-timer deadline backup: exact alarm so Doze cannot postpone it;
// wake lock held across the pause so ExoPlayer stops before sleep.
class SleepTimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PlaybackStore.SLEEP_TIMER_ACTION) return
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock =
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pulse:sleeptimer")
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        try {
            PlaybackStore.onSleepAlarmFired(context)
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private companion object {
        const val WAKE_LOCK_TIMEOUT_MS = 15_000L
    }
}
