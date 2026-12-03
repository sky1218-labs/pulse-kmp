package dev.pulse.kmp.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

/**
 * Sleep-timer deadline backup. Exact [android.app.AlarmManager.setAlarmClock] so Doze cannot
 * postpone it; wake lock held across the pause so the process cannot sleep before ExoPlayer stops.
 */
class SleepTimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PlaybackStore.SLEEP_TIMER_ACTION) return
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pulse:sleeptimer")
        lock.acquire(15_000L)
        try {
            PlaybackStore.onSleepAlarmFired(context)
        } finally {
            if (lock.isHeld) lock.release()
        }
    }
}
