package app.setmusicplayer.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/**
 * Wakes the sleep timer on time, even with the screen off and the CPU asleep
 * (audio offload lets it sleep during playback).
 *
 * - Long waits (the countdown): an exact `AlarmManager` alarm, plus a `Handler`
 *   post for when the phone is awake anyway. Whichever comes first runs.
 * - Short waits (the 2.5 s fade steps): a `Handler` post under a wake lock that
 *   times out by itself, so the fade can't stall halfway.
 */
class AlarmTimerScheduler(context: Context) : TimerScheduler {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val wakeLock = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SetMusicPlayer:sleepTimerFade")
        .apply { setReferenceCounted(false) }
    private val alarmIntent = PendingIntent.getBroadcast(
        app,
        0,
        Intent(app, TimerAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    private var pending: (() -> Unit)? = null
    private val fire = Runnable { runPending() }

    override fun now(): Long = SystemClock.elapsedRealtime()

    override fun schedule(time: Long, action: () -> Unit) {
        cancel()
        pending = action
        TimerAlarmReceiver.onAlarm = ::runPending
        val delay = (time - now()).coerceAtLeast(0)
        handler.postDelayed(fire, delay)
        if (delay > SHORT_WAIT_MS) {
            setAlarm(time)
        } else {
            wakeLock.acquire(delay + SHORT_WAIT_MS)
        }
    }

    override fun cancel() {
        pending = null
        handler.removeCallbacks(fire)
        alarms.cancel(alarmIntent)
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun runPending() {
        val action = pending ?: return
        pending = null
        handler.removeCallbacks(fire)
        alarms.cancel(alarmIntent)
        action()
    }

    private fun setAlarm(time: Long) {
        val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
        val exactAllowed = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        if (exactAllowed) {
            alarms.setExactAndAllowWhileIdle(type, time, alarmIntent)
        } else {
            alarms.setAndAllowWhileIdle(type, time, alarmIntent)
        }
    }

    private companion object {
        const val SHORT_WAIT_MS = 5_000L
    }
}

/** Receives the timer alarm and hands it to the running scheduler (same process). */
class TimerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        onAlarm?.invoke()
    }

    companion object {
        @Volatile
        var onAlarm: (() -> Unit)? = null
    }
}
