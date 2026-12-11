package app.setmusicplayer.playback

import android.app.PendingIntent
import app.setmusicplayer.core.Codec
import kotlinx.serialization.json.Json
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.setmusicplayer.App
import app.setmusicplayer.R
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.SecureRandomSource
import app.setmusicplayer.ui.MainActivity
import app.setmusicplayer.data.LastPlayed
import app.setmusicplayer.widget.PlayerWidget
import app.setmusicplayer.widget.WidgetState
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The only place audio plays (ARCHITECTURE §3.4). Keeps playing with the app
 * closed and the screen off; the notification and lock screen control it
 * through the media session, the app's screens through a MediaController.
 */
class PlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var engine: PlaybackEngine
    private var session: MediaSession? = null
    private val container get() = (application as App).container
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Where the queue came from: a playlist id, or a combination not saved (JSON text). */
    private data class Source(val list: String?, val expr: String?)

    private var source: Source? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as App).container
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        // Decode on the audio chip where the phone supports it, so the CPU can sleep.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder().setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build(),
            )
            .build()

        val output = ExoOutput(player)
        engine = PlaybackEngine(output, AlarmTimerScheduler(this), container.settings, SecureRandomSource(), container.levels)
        output.attach(engine)
        engine.onChange = ::publishExtras
        engine.onListened = { songId -> container.plays.record(songId, System.currentTimeMillis()) }
        // The screens follow playback through the session extras (SessionContract.NowPlaying).
        player.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) rememberLastPlayed()
                    if (events.containsAny(*NOW_PLAYING_EVENTS)) publishExtras()
                }
            },
        )

        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) })
        session = MediaSession.Builder(this, QueuePlayer(player, engine))
            .setCallback(Callback())
            .setSessionActivity(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .build()
        publishExtras()
    }

    private companion object {
        /** Resuming from the widget waits this long at most for the library to load. */
        const val RESUME_WAIT_MS = 5_000L

        val NOW_PLAYING_EVENTS = intArrayOf(
            Player.EVENT_MEDIA_ITEM_TRANSITION,
            Player.EVENT_TIMELINE_CHANGED,
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_POSITION_DISCONTINUITY,
            Player.EVENT_MEDIA_METADATA_CHANGED,
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        rememberLastPlayed()
        scope.cancel()
        PlayerWidget.show(this, PlayerWidget.lastPlayed(this))
        engine.release()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    private fun publishExtras() {
        session?.setSessionExtras(currentExtras())
        val item = player.currentMediaItem
        PlayerWidget.show(
            this,
            if (item == null) {
                PlayerWidget.lastPlayed(this)
            } else {
                WidgetState(item.mediaId, item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.artist?.toString().orEmpty(), player.playWhenReady)
            },
        )
    }

    /** Saves the current song, its source and position, for the widget (settings.json). */
    private fun rememberLastPlayed() {
        val item = player.currentMediaItem ?: return
        val from = source ?: return
        val last = LastPlayed(
            songId = item.mediaId,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            list = from.list,
            expr = from.expr,
            positionMs = player.currentPosition.coerceAtLeast(0),
        )
        container.settings.update { it.copy(lastPlayed = last) }
    }

    /** A widget button. Play with nothing loaded resumes the song played last. */
    private fun widgetButton(button: String): ListenableFuture<SessionResult> {
        when (button) {
            SessionContract.BUTTON_NEXT -> engine.next()
            SessionContract.BUTTON_PREVIOUS -> engine.previous()
            SessionContract.BUTTON_PLAY_PAUSE -> if (engine.current == null) return resume() else playPause()
            else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private fun playPause() {
        when {
            player.playWhenReady && player.playbackState != Player.STATE_ENDED -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                player.play()
            }
        }
    }

    /** Plays the saved song again from where it was, once the library has loaded. */
    private fun resume(): ListenableFuture<SessionResult> {
        val result = SettableFuture.create<SessionResult>()
        val last = container.settings.value.lastPlayed
        if (last == null) return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        scope.launch {
            withTimeoutOrNull(RESUME_WAIT_MS) { container.catalog.filterNotNull().first() }
            val ok = when {
                last.list != null -> playList(last.list, last.songId)
                last.expr != null -> playExpression(last.expr, last.songId)
                else -> false
            }
            if (ok && engine.current?.songId == last.songId) player.seekTo(last.positionMs)
            result.set(SessionResult(if (ok) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE))
        }
        return result
    }

    /** What the screens show (SessionContract.Extras), as of now. */
    private fun currentExtras(): Bundle {
        val item = player.currentMediaItem
        val now = item?.let {
            SessionContract.NowPlaying(
                songId = it.mediaId,
                title = it.mediaMetadata.title?.toString().orEmpty(),
                artist = it.mediaMetadata.artist?.toString().orEmpty(),
                playing = player.isPlaying,
                positionMs = player.currentPosition,
                durationMs = player.duration.takeIf { d -> d != C.TIME_UNSET } ?: 0,
                at = SystemClock.elapsedRealtime(),
            )
        }
        val extras = SessionContract.Extras(engine.mode, engine.lastTimerMinutes, engine.timerInfo(), now, engine.appVolume, engine.volumeBoost, engine.volumeSlider, engine.normalization)
        return SessionContract.toBundle(extras)
    }

    /** Plays a playlist (or All songs): its songs that have a file on this phone. */
    private fun playList(listId: String, startSongId: String?): Boolean {
        val catalog = container.catalog.value ?: return false
        return start(Source(listId, null)) { engine.play(catalog.tracks(listId), startSongId) }
    }

    /** Plays a combination that is not saved as a playlist; the queue is all that is left of it. */
    private fun playExpression(exprJson: String, startSongId: String? = null): Boolean {
        val catalog = container.catalog.value ?: return false
        val expr = runCatching { Codec.decodeExpr(Json.parseToJsonElement(exprJson)) }.getOrNull() ?: return false
        return start(Source(null, exprJson)) { engine.play(catalog.tracks(expr), startSongId) }
    }

    /** Runs [play] with [from] as the source, kept only if something plays. */
    private fun start(from: Source, play: () -> Boolean): Boolean {
        val before = source
        source = from
        val ok = play()
        if (ok) rememberLastPlayed() else source = before
        return ok
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            // Only this app's own screens may use the app's commands.
            if (controller.packageName == packageName) {
                val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                SessionContract.commands.forEach(commands::add)
                builder.setAvailableSessionCommands(commands.build())
            }
            return builder.build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == SessionContract.GET_STATE) {
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, currentExtras()))
            }
            val ok = when (customCommand.customAction) {
                SessionContract.PLAY_LIST -> playList(
                    args.getString(SessionContract.ARG_LIST) ?: return error(),
                    args.getString(SessionContract.ARG_START),
                )
                SessionContract.PLAY_EXPR -> playExpression(args.getString(SessionContract.ARG_EXPR) ?: return error())
                SessionContract.WIDGET_BUTTON -> return widgetButton(args.getString(SessionContract.ARG_BUTTON) ?: return error())
                SessionContract.SET_VOLUME -> {
                    engine.setAppVolume(args.getInt(SessionContract.ARG_PERCENT, -1).takeIf { it >= 0 } ?: return error(), args.getBoolean(SessionContract.ARG_SAVE))
                    true
                }
                SessionContract.SET_VOLUME_SLIDER -> {
                    engine.setVolumeSlider(args.getBoolean(SessionContract.ARG_ON))
                    true
                }
                SessionContract.SET_NORMALIZATION -> {
                    engine.setNormalization(Normalization.fromJson(args.getString(SessionContract.ARG_MODE)))
                    true
                }
                SessionContract.SET_VOLUME_BOOST -> {
                    engine.setVolumeBoost(args.getBoolean(SessionContract.ARG_ON))
                    true
                }
                SessionContract.SET_MODE -> {
                    val mode = args.getString(SessionContract.ARG_MODE)?.let { runCatching { PlayMode.fromJson(it) }.getOrNull() }
                        ?: return error()
                    engine.setMode(mode)
                    true
                }
                SessionContract.SET_TIMER -> {
                    val minutes = args.getInt(SessionContract.ARG_MINUTES)
                    if (minutes < 1) return error()
                    engine.setTimer(minutes)
                    true
                }
                SessionContract.CANCEL_TIMER -> {
                    engine.cancelTimer()
                    true
                }
                else -> return error()
            }
            return Futures.immediateFuture(SessionResult(if (ok) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE))
        }

        private fun error(): ListenableFuture<SessionResult> = Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
    }
}
