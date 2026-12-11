package app.setmusicplayer.playback

import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.PlayQueue
import app.setmusicplayer.core.RandomSource
import app.setmusicplayer.core.SleepTimer
import app.setmusicplayer.data.SettingsFile

/** A song ready to play: its local file and what the notification shows. */
data class Track(val songId: String, val uri: String, val title: String, val artist: String)

/** The audio player as the engine sees it (ExoPlayer in the app, a fake in tests). */
interface AudioOutput {
    /** Replaces the current track and starts it if [play]. */
    fun load(track: Track, play: Boolean)

    /** Loops the current track without a gap (used for [PlayMode.REPEAT_ONE]). */
    fun setRepeatOne(on: Boolean)

    fun pause()

    fun setVolume(volume: Float)

    /** True when playback should be running (also while buffering). */
    val playWhenReady: Boolean

    /** How far into the current track playback is. */
    val positionMs: Long

    fun seekToStart()
}

/** Monotonic time and one pending wake-up. */
interface TimerScheduler {
    /** Milliseconds on a clock that keeps counting while the phone sleeps. */
    fun now(): Long

    /** Calls [action] at [time] ([now]'s clock), replacing any earlier request. */
    fun schedule(time: Long, action: () -> Unit)

    fun cancel()
}

/** The sleep timer as screens show it: [remainingMs] measured at [at] ([TimerScheduler.now]). */
data class TimerInfo(val remainingMs: Long, val counting: Boolean, val at: Long)

/**
 * Everything the player does besides decoding audio (ARCHITECTURE §3.4): the
 * queue (core [PlayQueue], so phone and PC play in the same order), the play
 * mode, and the sleep timer (core [SleepTimer], SEMANTICS §8).
 *
 * Not thread-safe: call it from one thread (the main thread in the app).
 */
class PlaybackEngine(
    private val output: AudioOutput,
    private val scheduler: TimerScheduler,
    private val settings: SettingsFile,
    private val rng: RandomSource,
) {
    private var queue: PlayQueue? = null
    private var tracks: Map<String, Track> = emptyMap()
    private val timer = SleepTimer()
    private var failuresInARow = 0

    /** Called after the mode or the timer changes. */
    var onChange: () -> Unit = {}

    val mode: PlayMode get() = settings.value.playMode

    val lastTimerMinutes: Int get() = settings.value.lastTimerMinutes

    /** The app volume slider in percent (SEMANTICS §13); saved when the user lets go. */
    var appVolume: Int = settings.value.appVolume
        private set

    val volumeBoost: Boolean get() = settings.value.volumeBoost

    init {
        applyVolume()
    }

    /** Sets the app volume. [save]: the user let go of the slider, so it is stored. */
    fun setAppVolume(percent: Int, save: Boolean) {
        appVolume = percent.coerceIn(0, AppVolume.max(volumeBoost))
        if (save) settings.update { it.copy(appVolume = appVolume) }
        applyVolume()
        onChange()
    }

    /** "Volume up to 200%". Turning it off brings a louder volume back to 100 %. */
    fun setVolumeBoost(on: Boolean) {
        appVolume = appVolume.coerceAtMost(AppVolume.max(on))
        settings.update { it.copy(volumeBoost = on, appVolume = appVolume) }
        applyVolume()
        onChange()
    }

    /** The output gets the app volume times the sleep timer's fade (1 outside a fade). */
    private fun applyVolume(now: Long = scheduler.now()) {
        val fade = if (timer.state == SleepTimer.State.FADING) timer.volume(now) else 1f
        output.setVolume(AppVolume.gain(appVolume) * fade)
    }

    val current: Track? get() = queue?.current?.let(tracks::get)

    /**
     * Starts playing [list] (already evaluated, songs without a local file left
     * out) from [startSongId], or from the start. Returns false if [list] is empty.
     */
    fun play(list: List<Track>, startSongId: String?): Boolean {
        if (list.isEmpty()) return false
        tracks = list.associateBy { it.songId }
        queue = PlayQueue(list.map { it.songId }, mode, rng, startSongId)
        failuresInARow = 0
        output.setRepeatOne(mode == PlayMode.REPEAT_ONE)
        load(play = true)
        return true
    }

    fun next() = move { it.next() }

    /** Like most players: past the first seconds, Previous restarts the song. */
    fun previous() {
        if (current != null && output.positionMs > RESTART_THRESHOLD_MS) output.seekToStart() else move { it.previous() }
    }

    /** The current track finished on its own (never happens in repeat-one: the output loops it). */
    fun onTrackEnded() {
        val q = queue ?: return
        q.trackEnded()
        load(play = true)
    }

    /** The current track can't be played (file deleted, unreadable): skip it, unless every track failed. */
    fun onTrackFailed() {
        val q = queue ?: return
        failuresInARow++
        if (failuresInARow >= q.songs.size) {
            failuresInARow = 0
            output.pause()
            return
        }
        q.next()
        load(play = true)
    }

    /** The output started or stopped producing sound. */
    fun onPlayingChanged(playing: Boolean) {
        val now = scheduler.now()
        if (playing) failuresInARow = 0
        apply(if (playing) timer.onPlaying(now) else timer.onPaused(now))
        reschedule()
    }

    fun setMode(newMode: PlayMode) {
        settings.update { it.copy(playMode = newMode) }
        queue?.setMode(newMode)
        output.setRepeatOne(newMode == PlayMode.REPEAT_ONE)
        onChange()
    }

    fun setTimer(minutes: Int) {
        settings.update { it.copy(lastTimerMinutes = minutes) }
        apply(timer.set(minutes, scheduler.now(), output.playWhenReady))
        reschedule()
    }

    fun cancelTimer() {
        apply(timer.cancel(scheduler.now()))
        reschedule()
    }

    fun timerInfo(): TimerInfo? {
        val now = scheduler.now()
        val remaining = timer.remainingMs(now) ?: return null
        val counting = timer.state == SleepTimer.State.RUNNING || timer.state == SleepTimer.State.FADING
        return TimerInfo(remaining, counting, now)
    }

    /** Stops everything (the service is going away). */
    fun release() {
        scheduler.cancel()
        queue = null
    }

    private fun move(step: (PlayQueue) -> Unit) {
        val q = queue ?: return
        step(q)
        load(play = output.playWhenReady)
    }

    private fun load(play: Boolean) {
        val track = current ?: return
        output.load(track, play)
    }

    private fun onDeadline() {
        apply(timer.tick(scheduler.now()))
        reschedule()
    }

    private fun apply(effects: List<SleepTimer.Effect>) {
        for (effect in effects) {
            when (effect) {
                SleepTimer.Effect.START_FADE -> Unit // the volume follows in reschedule()
                SleepTimer.Effect.PAUSE -> output.pause()
                SleepTimer.Effect.RESTORE_VOLUME -> applyVolume()
            }
        }
    }

    /** Schedules the next wake-up: the countdown's end, or the next fade step. */
    private fun reschedule() {
        val now = scheduler.now()
        val deadline = timer.nextDeadline()
        when {
            deadline == null -> scheduler.cancel()
            timer.state == SleepTimer.State.FADING -> {
                applyVolume(now)
                scheduler.schedule(minOf(now + FADE_STEP_MS, deadline), ::onDeadline)
            }
            else -> scheduler.schedule(deadline, ::onDeadline)
        }
        onChange()
    }

    companion object {
        /** Volume steps during the fade-out. */
        const val FADE_STEP_MS = 50L

        /** Previous restarts the current song after this much of it has played. */
        const val RESTART_THRESHOLD_MS = 5_000L
    }
}
