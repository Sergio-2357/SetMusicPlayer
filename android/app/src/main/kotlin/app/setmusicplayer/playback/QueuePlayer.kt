package app.setmusicplayer.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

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
    // A Proxy, not Kotlin's `by listener`: delegation skips Player.Listener's Java
    // default methods (onIsPlayingChanged, ...), so the session would never hear
    // that music is playing and would not keep the service in the foreground.
    override fun addListener(listener: Player.Listener) {
        val wrapper = Proxy.newProxyInstance(
            Player.Listener::class.java.classLoader,
            arrayOf(Player.Listener::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                // Identity, so removeListener finds the wrapper again.
                "equals" -> return@newProxyInstance proxy === args?.get(0)
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                "toString" -> return@newProxyInstance "QueuePlayer.Listener($listener)"
            }
            val forwarded = if (method.name == "onAvailableCommandsChanged") arrayOf<Any>(availableCommands) else args
            try {
                method.invoke(listener, *(forwarded ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as Player.Listener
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
