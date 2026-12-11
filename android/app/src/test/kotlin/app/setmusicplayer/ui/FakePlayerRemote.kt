package app.setmusicplayer.ui

import app.setmusicplayer.AppContainer
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.SplitMix64
import app.setmusicplayer.playback.AudioOutput
import app.setmusicplayer.playback.FakeLevels
import app.setmusicplayer.playback.Normalization
import app.setmusicplayer.playback.PlaybackEngine
import app.setmusicplayer.playback.TimerScheduler
import app.setmusicplayer.playback.Track
import app.setmusicplayer.ui.player.PlayerRemote
import app.setmusicplayer.ui.player.PlayerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The real [PlaybackEngine] with a pretend audio player and a frozen clock, so
 * screen tests can play songs without the media service.
 */
class FakePlayerRemote(private val container: AppContainer) : PlayerRemote, AudioOutput, TimerScheduler {
    private val engine = PlaybackEngine(this, this, container.settings, SplitMix64(3), FakeLevels())
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state

    private var track: Track? = null
    private var playing = false
    override var positionMs = 83_000L

    init {
        engine.onChange = ::publish
        publish()
    }

    override fun connect() = Unit

    override fun disconnect() = Unit

    override fun refresh() = Unit

    override fun playExpression(expr: app.setmusicplayer.core.Expr, onResult: (Boolean) -> Unit) {
        val tracks = container.catalog.value?.tracks(expr).orEmpty()
        onResult(engine.play(tracks, null))
    }

    override fun playList(listId: String, startSongId: String?, onResult: (Boolean) -> Unit) {
        val tracks = container.catalog.value?.tracks(listId).orEmpty()
        onResult(engine.play(tracks, startSongId))
    }

    override fun togglePlayPause() = setPlaying(!playing)

    override fun next() = engine.next()

    override fun previous() = engine.previous()

    override fun seekTo(positionMs: Long) {
        this.positionMs = positionMs
        publish()
    }

    override fun setMode(mode: PlayMode) = engine.setMode(mode)

    override fun setTimer(minutes: Int) = engine.setTimer(minutes)

    override fun cancelTimer() = engine.cancelTimer()

    override fun setVolume(percent: Int, save: Boolean) = engine.setAppVolume(percent, save)

    override fun setVolumeBoost(on: Boolean) = engine.setVolumeBoost(on)

    override fun setVolumeSlider(on: Boolean) = engine.setVolumeSlider(on)

    override fun setNormalization(mode: Normalization) = engine.setNormalization(mode)

    // AudioOutput
    override fun load(track: Track, play: Boolean) {
        this.track = track
        setPlaying(play)
    }

    override fun setRepeatOne(on: Boolean) = Unit

    override fun play() = setPlaying(true)

    override fun pause() = setPlaying(false)

    override fun setVolume(volume: Float) = Unit

    override val playWhenReady: Boolean get() = playing

    override fun seekToStart() {
        positionMs = 0
        publish()
    }

    private fun setPlaying(value: Boolean) {
        playing = value
        engine.onPlayingChanged(value)
        publish()
    }

    // TimerScheduler: time stands still in screenshots.
    override fun now() = 0L

    override fun schedule(time: Long, action: () -> Unit) = Unit

    override fun cancel() = Unit

    private fun publish() {
        val t = track
        _state.value = PlayerState(
            songId = t?.songId,
            title = t?.title.orEmpty(),
            artist = t?.artist.orEmpty(),
            // Shown as paused-looking progress so screenshots don't depend on timing.
            isPlaying = playing,
            durationMs = t?.let { container.catalog.value?.song(it.songId)?.durationMs } ?: 0,
            positionMs = positionMs,
            at = android.os.SystemClock.elapsedRealtime(),
            mode = engine.mode,
            timer = engine.timerInfo()?.copy(at = android.os.SystemClock.elapsedRealtime()),
            lastTimerMinutes = engine.lastTimerMinutes,
            appVolume = engine.appVolume,
            volumeBoost = engine.volumeBoost,
            volumeSlider = engine.volumeSlider,
            normalization = engine.normalization,
        )
    }
}
