package app.setmusicplayer.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player

/**
 * The player the media session (notification, lock screen, headphones) sees:
 * ExoPlayer, except that next/previous go through the engine's queue. ExoPlayer
 * only ever holds the current song.
 */
class QueuePlayer(player: Player, private val engine: PlaybackEngine) : ForwardingPlayer(player) {
    private val queueCommands = listOf(
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    )

    private val hasQueue get() = engine.current != null

    /** Listener → our wrapper around it, so removeListener finds the right one. */
    private val wrappers = HashMap<Player.Listener, Player.Listener>()

    // ForwardingPlayer passes ExoPlayer's own command list to listeners; the
    // session would then forget next/previous. Report ours instead.
    override fun addListener(listener: Player.Listener) {
        val wrapper = object : Player.Listener by listener {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
                listener.onAvailableCommandsChanged(this@QueuePlayer.availableCommands)
        }
        wrappers[listener] = wrapper
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        wrappers.remove(listener)?.let { super.removeListener(it) }
    }

    override fun getAvailableCommands(): Player.Commands {
        val commands = super.getAvailableCommands()
        return if (hasQueue) commands.buildUpon().addAll(*queueCommands.toIntArray()).build() else commands
    }

    override fun isCommandAvailable(command: Int): Boolean =
        (hasQueue && command in queueCommands) || super.isCommandAvailable(command)

    override fun hasNextMediaItem() = hasQueue

    override fun hasPreviousMediaItem() = hasQueue

    override fun seekToNext() = engine.next()

    override fun seekToNextMediaItem() = engine.next()

    override fun seekToPrevious() = engine.previous()

    override fun seekToPreviousMediaItem() = engine.previous()
}
