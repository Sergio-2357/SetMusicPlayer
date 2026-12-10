package app.setmusicplayer.ui.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.playback.PlaybackService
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

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) = publish()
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
            controller = runCatching { f.get() }.getOrNull()?.also {
                it.addListener(playerListener)
                publish()
            }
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

    private fun send(action: String, args: Bundle): ListenableFuture<SessionResult>? =
        controller?.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)

    private fun publish() {
        val c = controller ?: return
        val extras = SessionContract.fromBundle(c.sessionExtras)
        val item = c.currentMediaItem
        _state.value = PlayerState(
            songId = item?.mediaId,
            title = item?.mediaMetadata?.title?.toString().orEmpty(),
            artist = item?.mediaMetadata?.artist?.toString().orEmpty(),
            isPlaying = c.isPlaying,
            durationMs = c.duration.takeIf { it != C.TIME_UNSET } ?: 0,
            positionMs = c.currentPosition,
            at = SystemClock.elapsedRealtime(),
            mode = extras.mode,
            timer = extras.timer,
            lastTimerMinutes = extras.lastTimerMinutes,
        )
    }
}
