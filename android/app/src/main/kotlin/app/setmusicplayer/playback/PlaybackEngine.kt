package app.setmusicplayer.playback

import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.PlayQueue
import app.setmusicplayer.core.RandomSource
import app.setmusicplayer.core.SleepTimer
import app.setmusicplayer.data.SettingsFile

/** A song ready to play: its local file and what the notification shows. */
data class Track(val songId: String, val uri: String, val title: String, val artist: String, val durationMs: Long = 0)

/** The audio player as the engine sees it (ExoPlayer in the app, a fake in tests). */
interface AudioOutput {
    /** Replaces the current track and starts it if [play]. */
    fun load(track: Track, play: Boolean)

    /** Loops the current track without a gap (used for [PlayMode.REPEAT_ONE]). */
    fun setRepeatOne(on: Boolean)

    fun pause()

    /** Starts the loaded track (after waiting for its levels). */
    fun play()

    fun setVolume(volume: Float)

    /** True when playback should be running (also while buffering). */
    val playWhenReady: Boolean

    /** How far into the current track playback is. */
    val positionMs: Long

    fun seekToStart()
}

/** Songs' measured levels for normalization (SEMANTICS §14). */
interface LevelSource {
    /** The levels of [songId] if it was measured before. */
    fun known(songId: String): Levels?

    /**
     * Measures [track] and calls [done] on the engine's thread, within a few
     * seconds: with null if that took longer or failed (a later result is kept).
     */
    fun measure(track: Track, done: (Levels?) -> Unit)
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
 * mode, the sleep timer (core [SleepTimer], SEMANTICS §8) and the volume:
 * normalization (§14) × app volume (§13) × the timer's fade.
 *
 * Not thread-safe: call it from one thread (the main thread in the app).
 */
class PlaybackEngine(
    private val output: AudioOutput,
    private val scheduler: TimerScheduler,
    private val settings: SettingsFile,
    private val rng: RandomSource,
    private val levels: LevelSource,
) {
    private var queue: PlayQueue? = null
    private var tracks: Map<String, Track> = emptyMap()
    private val timer = SleepTimer()
    private var failuresInARow = 0

    /** Called after the mode or the timer changes. */
    var onChange: () -> Unit = {}

    /** A song was listened to (SEMANTICS §15): at most once per time it is played through. */
    var onListened: (songId: String) -> Unit = {}

    // Listening time of the current pass through [passTrack] (SEMANTICS §15).
    private var passTrack: Track? = null
    private var listenedMs = 0L
    private var playingSince: Long? = null
    private var listenCounted = false

    val mode: PlayMode get() = settings.value.playMode

    val lastTimerMinutes: Int get() = settings.value.lastTimerMinutes

    /** The app volume slider in percent (SEMANTICS §13); saved when the user lets go. */
    var appVolume: Int = settings.value.appVolume
        private set

    val volumeBoost: Boolean get() = settings.value.volumeBoost

    /** The app volume slider is shown and used; while off, the app volume counts as 100 %. */
    val volumeSlider: Boolean get() = settings.value.volumeSlider

    val normalization: Normalization get() = settings.value.normalization

    /** The current song's normalization gain (1 when off or not measured). */
    private var trackGain = 1f

    /** The track whose levels are being waited for, if any, and whether it should then play. */
    private var waitingFor: Track? = null
    private var playWhenMeasured = false

    /** Playback should run: the output plays, or a track waits for its levels to play. */
    private val wantsToPlay get() = output.playWhenReady || (waitingFor != null && playWhenMeasured)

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

    fun setVolumeSlider(on: Boolean) {
        settings.update { it.copy(volumeSlider = on) }
        applyVolume()
        onChange()
    }

    /** Applies to the current song at once if it was measured, otherwise from the next one. */
    fun setNormalization(mode: Normalization) {
        settings.update { it.copy(normalization = mode) }
        val track = current
        trackGain = track?.let { levels.known(it.songId) }?.let(mode::gain) ?: 1f
        if (track != null && mode != Normalization.OFF && levels.known(track.songId) == null) levels.measure(track) {}
        applyVolume()
        onChange()
    }

    /** The output gets normalization × app volume × the sleep timer's fade (1 outside a fade). */
    private fun applyVolume(now: Long = scheduler.now()) {
        val fade = if (timer.state == SleepTimer.State.FADING) timer.volume(now) else 1f
        val app = if (volumeSlider) AppVolume.gain(appVolume) else 1f
        output.setVolume(trackGain * app * fade)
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
        if (current != null && output.positionMs > RESTART_THRESHOLD_MS) {
            endPass()
            output.seekToStart()
        } else {
            move { it.previous() }
        }
    }

    /** Repeat one: the output started the song again by itself. */
    fun onTrackLooped() = endPass()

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
        if (playing) {
            if (playingSince == null) playingSince = now
        } else {
            takeListened(now)
            playingSince = null
            checkListened()
        }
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
        endPass()
        waitingFor = null
        scheduler.cancel()
        queue = null
    }

    private fun move(step: (PlayQueue) -> Unit) {
        val q = queue ?: return
        step(q)
        load(play = wantsToPlay)
    }

    /**
     * Loads the current track. With normalization on and the song not measured
     * yet, it is loaded paused and starts once measured (or after the wait).
     */
    private fun load(play: Boolean) {
        val track = current ?: return
        endPass()
        passTrack = track
        val mode = normalization
        val known = levels.known(track.songId)
        if (mode == Normalization.OFF || known != null) {
            waitingFor = null
            trackGain = known?.let(mode::gain) ?: 1f
            applyVolume()
            output.load(track, play)
            prepareUpcoming()
            return
        }
        waitingFor = track
        playWhenMeasured = play
        trackGain = 1f
        applyVolume()
        output.load(track, play = false)
        levels.measure(track) { measured ->
            if (waitingFor !== track) return@measure // moved on meanwhile
            waitingFor = null
            if (measured != null) trackGain = mode.gain(measured)
            applyVolume()
            if (play) output.play()
            prepareUpcoming()
        }
    }

    /** Measures the song after the current one now, so it can start without waiting. */
    private fun prepareUpcoming() {
        if (normalization == Normalization.OFF) return
        val next = queue?.upcoming()?.let(tracks::get) ?: return
        if (levels.known(next.songId) == null) levels.measure(next) {}
    }

    /** Adds the time played since the last call to this pass. */
    private fun takeListened(now: Long) {
        val since = playingSince ?: return
        listenedMs += now - since
        playingSince = now
    }

    /** Counts the pass once it reaches half the song or 4 minutes. */
    private fun checkListened() {
        val track = passTrack ?: return
        val needed = if (track.durationMs > 0) minOf(track.durationMs / 2, LISTEN_MAX_MS) else LISTEN_MAX_MS
        if (!listenCounted && listenedMs >= needed) {
            listenCounted = true
            onListened(track.songId)
        }
    }

    /** The current pass is over (song changed, restarted or looped): count it if long enough. */
    private fun endPass() {
        takeListened(scheduler.now())
        checkListened()
        listenedMs = 0
        listenCounted = false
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

        /** A listen counts after half the song, or after this long (SEMANTICS §15). */
        const val LISTEN_MAX_MS = 4 * 60_000L
    }
}
