package app.setmusicplayer.ui.player

import android.os.SystemClock
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.playback.Normalization
import app.setmusicplayer.playback.TimerInfo
import kotlinx.coroutines.flow.StateFlow

/** What the screens show about playback. Positions are measured at [at] (elapsed realtime). */
data class PlayerState(
    val songId: String? = null,
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val at: Long = 0,
    val mode: PlayMode = PlayMode.IN_ORDER,
    val timer: TimerInfo? = null,
    val lastTimerMinutes: Int = 30,
    /** The app volume slider in percent (SEMANTICS §13). */
    val appVolume: Int = 100,
    /** "Volume up to 200%" (Settings). */
    val volumeBoost: Boolean = false,
    /** "Volume slider" (Settings): the player shows it. */
    val volumeSlider: Boolean = false,
    /** Volume normalization (Settings, SEMANTICS §14). */
    val normalization: Normalization = Normalization.OFF,
) {
    fun positionNow(now: Long = SystemClock.elapsedRealtime()): Long {
        val position = if (isPlaying) positionMs + (now - at) else positionMs
        return if (durationMs > 0) position.coerceIn(0, durationMs) else position.coerceAtLeast(0)
    }

    /** Time left on the sleep timer, or null if none is set. */
    fun timerRemainingNow(now: Long = SystemClock.elapsedRealtime()): Long? {
        val t = timer ?: return null
        return if (t.counting) (t.remainingMs - (now - t.at)).coerceAtLeast(0) else t.remainingMs
    }
}

/**
 * The screens' handle on the playback service. Connected only while the app is
 * visible ([connect]/[disconnect]); playback itself goes on without it.
 */
interface PlayerRemote {
    val state: StateFlow<PlayerState>

    fun connect()

    fun disconnect()

    /** Updates [state] from the service now (the app came back to the foreground). */
    fun refresh()

    /** Plays a playlist (or `all`) from [startSongId]; [onResult] gets false if nothing could be played. */
    fun playList(listId: String, startSongId: String?, onResult: (Boolean) -> Unit)

    /** Plays a combination of playlists without saving it; [onResult] gets false if nothing could be played. */
    fun playExpression(expr: Expr, onResult: (Boolean) -> Unit)

    fun togglePlayPause()

    fun next()

    fun previous()

    fun seekTo(positionMs: Long)

    fun setMode(mode: PlayMode)

    fun setTimer(minutes: Int)

    fun cancelTimer()

    /** Moves the app volume slider; [save] when the user lets go. */
    fun setVolume(percent: Int, save: Boolean)

    fun setVolumeBoost(on: Boolean)

    fun setVolumeSlider(on: Boolean)

    fun setNormalization(mode: Normalization)
}
