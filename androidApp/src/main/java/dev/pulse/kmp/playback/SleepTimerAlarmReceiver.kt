package dev.pulse.kmp.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

/**
 * Receives the AlarmManager backup for the sleep-timer deadline. The
 * alarm is an exact [android.app.AlarmManager.setAlarmClock] so Doze
 * cannot postpone a 45-minute timer by hours. The wake lock is held
 * across the pause itself: posting the work and returning would let
 * the process drop back to sleep before ExoPlayer was told to stop.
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
