package app.setmusicplayer.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand
import app.setmusicplayer.core.PlayMode

/**
 * What the app's screens and [PlaybackService] say to each other through the
 * media session, beyond the standard play/pause/next/seek.
 */
object SessionContract {
    const val PLAY_LIST = "app.setmusicplayer.PLAY_LIST"
    const val SET_MODE = "app.setmusicplayer.SET_MODE"
    const val SET_TIMER = "app.setmusicplayer.SET_TIMER"
    const val CANCEL_TIMER = "app.setmusicplayer.CANCEL_TIMER"

    /** PLAY_LIST: a playlist id, or `all` for All songs. */
    const val ARG_LIST = "list"

    /** PLAY_LIST: the song to start with (optional). */
    const val ARG_START = "start"
    const val ARG_MODE = "mode"
    const val ARG_MINUTES = "minutes"

    val commands = listOf(PLAY_LIST, SET_MODE, SET_TIMER, CANCEL_TIMER).map { SessionCommand(it, Bundle.EMPTY) }

    // Session extras: the mode and the sleep timer, sent whenever they change.
    private const val EXTRA_MODE = "mode"
    private const val EXTRA_LAST_MINUTES = "lastTimerMinutes"
    private const val EXTRA_TIMER_REMAINING = "timerRemainingMs"
    private const val EXTRA_TIMER_COUNTING = "timerCounting"
    private const val EXTRA_TIMER_AT = "timerAt"

    data class Extras(val mode: PlayMode, val lastTimerMinutes: Int, val timer: TimerInfo?)

    fun toBundle(extras: Extras) = Bundle().apply {
        putString(EXTRA_MODE, extras.mode.json)
        putInt(EXTRA_LAST_MINUTES, extras.lastTimerMinutes)
        extras.timer?.let {
            putLong(EXTRA_TIMER_REMAINING, it.remainingMs)
            putBoolean(EXTRA_TIMER_COUNTING, it.counting)
            putLong(EXTRA_TIMER_AT, it.at)
        }
    }

    fun fromBundle(bundle: Bundle): Extras = Extras(
        mode = bundle.getString(EXTRA_MODE)?.let { runCatching { PlayMode.fromJson(it) }.getOrNull() } ?: PlayMode.IN_ORDER,
        lastTimerMinutes = bundle.getInt(EXTRA_LAST_MINUTES, 30),
        timer = if (bundle.containsKey(EXTRA_TIMER_REMAINING)) {
            TimerInfo(bundle.getLong(EXTRA_TIMER_REMAINING), bundle.getBoolean(EXTRA_TIMER_COUNTING), bundle.getLong(EXTRA_TIMER_AT))
        } else {
            null
        },
    )
}
