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

    /** Plays a combination of playlists that is not saved (ARG_EXPR). */
    const val PLAY_EXPR = "app.setmusicplayer.PLAY_EXPR"

    /** PLAY_EXPR: the expression as FORMAT §4.1 JSON text. */
    const val ARG_EXPR = "expr"

    /** Asks for the current [Extras]; the reply's extras hold them (see [toBundle]). */
    const val GET_STATE = "app.setmusicplayer.GET_STATE"

    /** PLAY_LIST: a playlist id, or `all` for All songs. */
    const val ARG_LIST = "list"

    /** PLAY_LIST: the song to start with (optional). */
    const val ARG_START = "start"
    const val ARG_MODE = "mode"
    const val ARG_MINUTES = "minutes"

    /** The app volume slider (SEMANTICS §13): ARG_PERCENT, ARG_SAVE (the user let go). */
    const val SET_VOLUME = "app.setmusicplayer.SET_VOLUME"

    /** "Volume up to 200%": ARG_ON. */
    const val SET_VOLUME_BOOST = "app.setmusicplayer.SET_VOLUME_BOOST"
    /** "Volume slider" (Settings): ARG_ON. */
    const val SET_VOLUME_SLIDER = "app.setmusicplayer.SET_VOLUME_SLIDER"

    /** Volume normalization (SEMANTICS §14): ARG_MODE, a [Normalization] json name. */
    const val SET_NORMALIZATION = "app.setmusicplayer.SET_NORMALIZATION"
    const val ARG_PERCENT = "percent"
    const val ARG_SAVE = "save"
    const val ARG_ON = "on"

    /**
     * A home-screen widget button (ARG_BUTTON). Unlike the standard commands, Play
     * also works with nothing loaded: it resumes the song played last.
     */
    const val WIDGET_BUTTON = "app.setmusicplayer.WIDGET_BUTTON"
    const val ARG_BUTTON = "button"
    const val BUTTON_PLAY_PAUSE = "playPause"
    const val BUTTON_NEXT = "next"
    const val BUTTON_PREVIOUS = "previous"

    val commands = listOf(PLAY_LIST, PLAY_EXPR, SET_MODE, SET_TIMER, CANCEL_TIMER, SET_VOLUME, SET_VOLUME_BOOST, SET_VOLUME_SLIDER, SET_NORMALIZATION, WIDGET_BUTTON, GET_STATE).map { SessionCommand(it, Bundle.EMPTY) }

    // Session extras: the mode and the sleep timer, sent whenever they change.
    private const val EXTRA_MODE = "mode"
    private const val EXTRA_LAST_MINUTES = "lastTimerMinutes"
    private const val EXTRA_TIMER_REMAINING = "timerRemainingMs"
    private const val EXTRA_TIMER_COUNTING = "timerCounting"
    private const val EXTRA_TIMER_AT = "timerAt"
    private const val EXTRA_VOLUME = "appVolume"
    private const val EXTRA_VOLUME_BOOST = "volumeBoost"
    private const val EXTRA_VOLUME_SLIDER = "volumeSlider"
    private const val EXTRA_NORMALIZATION = "normalization"

    // ...and what is playing. The screens read this, not the MediaController's own
    // player state, which the controller can hold back while it waits on a command.
    private const val EXTRA_SONG = "song"
    private const val EXTRA_TITLE = "title"
    private const val EXTRA_ARTIST = "artist"
    private const val EXTRA_PLAYING = "playing"
    private const val EXTRA_POSITION = "positionMs"
    private const val EXTRA_DURATION = "durationMs"
    private const val EXTRA_AT = "at"

    /** The current song; [positionMs] was measured at [at] (elapsed realtime, the same clock in every process). */
    data class NowPlaying(
        val songId: String,
        val title: String,
        val artist: String,
        val playing: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val at: Long,
    )

    data class Extras(
        val mode: PlayMode,
        val lastTimerMinutes: Int,
        val timer: TimerInfo?,
        val now: NowPlaying? = null,
        val appVolume: Int = AppVolume.DEFAULT,
        val volumeBoost: Boolean = false,
        val volumeSlider: Boolean = false,
        val normalization: Normalization = Normalization.OFF,
    )

    fun toBundle(extras: Extras) = Bundle().apply {
        putString(EXTRA_MODE, extras.mode.json)
        putInt(EXTRA_LAST_MINUTES, extras.lastTimerMinutes)
        putInt(EXTRA_VOLUME, extras.appVolume)
        putBoolean(EXTRA_VOLUME_BOOST, extras.volumeBoost)
        putBoolean(EXTRA_VOLUME_SLIDER, extras.volumeSlider)
        putString(EXTRA_NORMALIZATION, extras.normalization.json)
        extras.timer?.let {
            putLong(EXTRA_TIMER_REMAINING, it.remainingMs)
            putBoolean(EXTRA_TIMER_COUNTING, it.counting)
            putLong(EXTRA_TIMER_AT, it.at)
        }
        extras.now?.let {
            putString(EXTRA_SONG, it.songId)
            putString(EXTRA_TITLE, it.title)
            putString(EXTRA_ARTIST, it.artist)
            putBoolean(EXTRA_PLAYING, it.playing)
            putLong(EXTRA_POSITION, it.positionMs)
            putLong(EXTRA_DURATION, it.durationMs)
            putLong(EXTRA_AT, it.at)
        }
    }

    fun fromBundle(bundle: Bundle): Extras = Extras(
        mode = bundle.getString(EXTRA_MODE)?.let { runCatching { PlayMode.fromJson(it) }.getOrNull() } ?: PlayMode.IN_ORDER,
        lastTimerMinutes = bundle.getInt(EXTRA_LAST_MINUTES, 30),
        appVolume = bundle.getInt(EXTRA_VOLUME, AppVolume.DEFAULT),
        volumeBoost = bundle.getBoolean(EXTRA_VOLUME_BOOST),
        volumeSlider = bundle.getBoolean(EXTRA_VOLUME_SLIDER),
        normalization = Normalization.fromJson(bundle.getString(EXTRA_NORMALIZATION)),
        timer = if (bundle.containsKey(EXTRA_TIMER_REMAINING)) {
            TimerInfo(bundle.getLong(EXTRA_TIMER_REMAINING), bundle.getBoolean(EXTRA_TIMER_COUNTING), bundle.getLong(EXTRA_TIMER_AT))
        } else {
            null
        },
        now = bundle.getString(EXTRA_SONG)?.let { song ->
            NowPlaying(
                song,
                bundle.getString(EXTRA_TITLE).orEmpty(),
                bundle.getString(EXTRA_ARTIST).orEmpty(),
                bundle.getBoolean(EXTRA_PLAYING),
                bundle.getLong(EXTRA_POSITION),
                bundle.getLong(EXTRA_DURATION),
                bundle.getLong(EXTRA_AT),
            )
        },
    )
}
