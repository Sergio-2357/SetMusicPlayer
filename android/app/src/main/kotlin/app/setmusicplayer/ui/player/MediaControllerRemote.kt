package app.setmusicplayer.ui.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import app.setmusicplayer.core.Codec
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.playback.PlaybackService
import app.setmusicplayer.playback.Normalization
import app.setmusicplayer.playback.SessionContract
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** [PlayerRemote] over a Media3 MediaController connected to [PlaybackService]. */
class MediaControllerRemote(context: Context) : PlayerRemote {
    private val context = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(this.context)
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    /** The service sends what the screens show as session extras (SessionContract.Extras). */
    private val controllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) = publish(extras)
    }

    /** True once the service has accepted the connection. */
    val isConnected: Boolean get() = controller != null

    override fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).setListener(controllerListener).buildAsync()
        future = f
        f.addListener({
            if (future !== f) return@addListener
            controller = runCatching { f.get() }.getOrNull()
            refresh()
        }, mainExecutor)
    }

    /** Asks the service what is playing right now, rather than trusting what arrived before. */
    override fun refresh() {
        val result = send(SessionContract.GET_STATE, Bundle.EMPTY) ?: return
        result.addListener({
            runCatching { result.get() }.getOrNull()
                ?.takeIf { it.resultCode == SessionResult.RESULT_SUCCESS }
                ?.let { publish(it.extras) }
        }, mainExecutor)
    }

    override fun disconnect() {
        future?.let(MediaController::releaseFuture)
        future = null
        controller = null
    }

    override fun playList(listId: String, startSongId: String?, onResult: (Boolean) -> Unit) {
        val args = Bundle().apply {
            putString(SessionContract.ARG_LIST, listId)
            startSongId?.let { putString(SessionContract.ARG_START, it) }
        }
        val result = send(SessionContract.PLAY_LIST, args) ?: return onResult(false)
        result.addListener({
            onResult(runCatching { result.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false))
        }, mainExecutor)
    }

    override fun playExpression(expr: Expr, onResult: (Boolean) -> Unit) {
        val args = Bundle().apply { putString(SessionContract.ARG_EXPR, Codec.encodeExpr(expr).toString()) }
        val result = send(SessionContract.PLAY_EXPR, args) ?: return onResult(false)
        result.addListener({
            onResult(runCatching { result.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false))
        }, mainExecutor)
    }

    override fun togglePlayPause() {
        val c = controller ?: return
        if (c.playWhenReady) c.pause() else c.play()
    }

    override fun next() {
        controller?.seekToNext()
    }

    override fun previous() {
        controller?.seekToPrevious()
    }

    override fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs)
    }

    override fun setMode(mode: PlayMode) {
        send(SessionContract.SET_MODE, Bundle().apply { putString(SessionContract.ARG_MODE, mode.json) })
    }

    override fun setTimer(minutes: Int) {
        send(SessionContract.SET_TIMER, Bundle().apply { putInt(SessionContract.ARG_MINUTES, minutes) })
    }

    override fun cancelTimer() {
        send(SessionContract.CANCEL_TIMER, Bundle.EMPTY)
    }

    override fun setVolume(percent: Int, save: Boolean) {
        send(SessionContract.SET_VOLUME, Bundle().apply { putInt(SessionContract.ARG_PERCENT, percent); putBoolean(SessionContract.ARG_SAVE, save) })
    }

    override fun setVolumeBoost(on: Boolean) {
        send(SessionContract.SET_VOLUME_BOOST, Bundle().apply { putBoolean(SessionContract.ARG_ON, on) })
    }

    override fun setVolumeSlider(on: Boolean) {
        send(SessionContract.SET_VOLUME_SLIDER, Bundle().apply { putBoolean(SessionContract.ARG_ON, on) })
    }

    override fun setNormalization(mode: Normalization) {
        send(SessionContract.SET_NORMALIZATION, Bundle().apply { putString(SessionContract.ARG_MODE, mode.json) })
    }

    private fun send(action: String, args: Bundle): ListenableFuture<SessionResult>? =
        controller?.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)

    private fun publish(bundle: Bundle) {
        val extras = SessionContract.fromBundle(bundle)
        val now = extras.now
        _state.value = PlayerState(
            songId = now?.songId,
            title = now?.title.orEmpty(),
            artist = now?.artist.orEmpty(),
            isPlaying = now?.playing == true,
            durationMs = now?.durationMs ?: 0,
            positionMs = now?.positionMs ?: 0,
            at = now?.at ?: SystemClock.elapsedRealtime(),
            mode = extras.mode,
            timer = extras.timer,
            lastTimerMinutes = extras.lastTimerMinutes,
            appVolume = extras.appVolume,
            volumeBoost = extras.volumeBoost,
            volumeSlider = extras.volumeSlider,
            normalization = extras.normalization,
        )
    }
}
