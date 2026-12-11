package app.setmusicplayer.ui.player

import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.setmusicplayer.R
import app.setmusicplayer.ui.common.showCover
import app.setmusicplayer.databinding.ViewMiniPlayerBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The bar above the bottom navigation while something is loaded. Hidden while
 * the Now playing screen is open ([hiddenByScreen]).
 */
class MiniPlayer(
    private val b: ViewMiniPlayerBinding,
    private val player: PlayerRemote,
    private val onOpen: () -> Unit,
) {
    val hiddenByScreen = MutableStateFlow(false)

    fun bind(owner: LifecycleOwner) {
        b.body.setOnClickListener { onOpen() }
        b.playPause.setOnClickListener { player.togglePlayPause() }
        b.next.setOnClickListener { player.next() }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(player.state, hiddenByScreen) { state, hidden -> state to hidden }.collect { (state, hidden) ->
                        b.root.isVisible = state.songId != null && !hidden
                        if (b.cover.getTag(R.id.tag_cover_song) != state.songId) b.cover.showCover(state.songId, R.drawable.ic_song, R.color.accent)
                        b.title.text = state.title
                        b.artist.text = state.artist
                        b.playPause.setImageResource(if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                        b.playPause.contentDescription = b.root.context.getString(if (state.isPlaying) R.string.pause else R.string.play)
                        updateProgress()
                    }
                }
                launch {
                    while (true) {
                        delay(1000)
                        if (b.root.isVisible && player.state.value.isPlaying) updateProgress()
                    }
                }
            }
        }
    }

    private fun updateProgress() {
        val state = player.state.value
        b.progress.progress = if (state.durationMs > 0) (state.positionNow() * 1000 / state.durationMs).toInt() else 0
    }
}
