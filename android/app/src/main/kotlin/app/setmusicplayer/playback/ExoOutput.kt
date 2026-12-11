package app.setmusicplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import android.os.Handler
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import android.media.audiofx.LoudnessEnhancer

/** [AudioOutput] on ExoPlayer; reports the player's events back to the engine. */
class ExoOutput(private val player: ExoPlayer) : AudioOutput {
    private var engine: PlaybackEngine? = null

    /** Last "playing" reported to the engine. */
    private var playing = false

    private val handler = Handler(player.applicationLooper)

    fun attach(engine: PlaybackEngine) {
        this.engine = engine
        player.addListener(
            object : Player.Listener {
                // "Playing" for the sleep timer means the user wants music and nothing
                // (a phone call, another app's audio) holds it back. It deliberately
                // stays true while the next song loads, so a song change is never
                // mistaken for a pause.
                override fun onEvents(player: Player, events: Player.Events) {
                    val now = player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                    if (now != playing) {
                        playing = now
                        engine.onPlayingChanged(now)
                    }
                }

                // Load the next song after ExoPlayer has told every listener (the media
                // session too) about this one: changing the player inside its own callback
                // can leave the session, and so the screens, behind.
                // Repeat one: ExoPlayer starts the song again by itself.
                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) handler.post { engine.onTrackLooped() }
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) handler.post { engine.onTrackEnded() }
                }

                override fun onPlayerError(error: PlaybackException) {
                    handler.post { engine.onTrackFailed() }
                }
            },
        )
    }

    override fun load(track: Track, play: Boolean) {
        player.setMediaItem(track.toMediaItem())
        player.prepare()
        player.playWhenReady = play
    }

    override fun setRepeatOne(on: Boolean) {
        player.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    override fun pause() = player.pause()

    override fun play() = player.play()

    /** Only while the volume is above 100 % (ExoPlayer's own volume stops at 1). */
    private var enhancer: LoudnessEnhancer? = null
    private var enhancerSession = 0

    override fun setVolume(volume: Float) {
        val boost = AppVolume.boostMillibels(volume)
        player.volume = volume.coerceAtMost(1f)
        if (boost == 0) {
            enhancer?.release()
            enhancer = null
            return
        }
        try {
            val session = player.audioSessionId
            if (enhancer == null || enhancerSession != session) {
                enhancer?.release()
                enhancer = LoudnessEnhancer(session).also { it.enabled = true }
                enhancerSession = session
            }
            enhancer?.setTargetGain(boost)
        } catch (e: RuntimeException) {
            // No loudness effect on this device: stay at 100 %.
            enhancer = null
        }
    }

    override val playWhenReady: Boolean get() = player.playWhenReady

    override val positionMs: Long get() = player.currentPosition

    override fun seekToStart() = player.seekTo(0)
}

fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(songId)
    .setUri(uri)
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build())
    .build()
