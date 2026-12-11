package app.setmusicplayer.ui.player

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.setmusicplayer.R
import app.setmusicplayer.playback.AppVolume
import app.setmusicplayer.ui.common.showCover
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.databinding.FragmentPlayerBinding
import app.setmusicplayer.ui.MainViewModel
import app.setmusicplayer.ui.common.Format
import app.setmusicplayer.ui.navigator
import com.google.android.material.slider.Slider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Now playing: the song, its progress, controls, play mode and sleep timer. */
class PlayerFragment : Fragment() {
    private val vm: MainViewModel by activityViewModels { MainViewModel.Factory }
    private var _binding: FragmentPlayerBinding? = null
    private val binding get() = _binding!!
    private var dragging = false
    private var volumeDragging = false

    private val modeButtons = mapOf(
        PlayMode.IN_ORDER to R.id.modeInOrder,
        PlayMode.SHUFFLE to R.id.modeShuffle,
        PlayMode.REPEAT_ONE to R.id.modeRepeatOne,
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val player = vm.player
        binding.toolbar.title.setText(R.string.now_playing)
        binding.toolbar.back.isVisible = true
        binding.toolbar.back.setOnClickListener { navigator.back() }
        binding.playPause.setOnClickListener { player.togglePlayPause() }
        binding.next.setOnClickListener { player.next() }
        binding.previous.setOnClickListener { player.previous() }
        binding.modes.addOnButtonCheckedListener { _, id, checked ->
            val mode = modeButtons.entries.firstOrNull { it.value == id }?.key
            if (checked && mode != null && mode != player.state.value.mode) player.setMode(mode)
        }
        binding.timer.setOnClickListener { TimerDialog.show(requireContext(), player) }
        // Live while dragging; stored when the finger lifts.
        binding.volume.addOnChangeListener { _, value, fromUser ->
            binding.volumeLabel.text = getString(R.string.percent, value.toInt())
            if (fromUser) player.setVolume(value.toInt(), save = !volumeDragging)
        }
        binding.volume.addOnSliderTouchListener(
            object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    volumeDragging = true
                }

                override fun onStopTrackingTouch(slider: Slider) {
                    volumeDragging = false
                    player.setVolume(slider.value.toInt(), save = true)
                }
            },
        )
        binding.seek.addOnSliderTouchListener(
            object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    dragging = true
                }

                override fun onStopTrackingTouch(slider: Slider) {
                    dragging = false
                    player.seekTo((slider.value * player.state.value.durationMs).toLong())
                }
            },
        )

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { player.state.collect(::show) }
                // Position and countdown move on their own: refresh twice a second, only while visible.
                launch {
                    while (true) {
                        tick()
                        delay(500)
                    }
                }
            }
        }
    }

    private fun show(state: PlayerState) {
        if (binding.cover.getTag(R.id.tag_cover_song) != state.songId) binding.cover.showCover(state.songId, R.drawable.ic_song, R.color.accent)
        binding.songTitle.text = state.title
        binding.songArtist.text = state.artist
        binding.playPause.setImageResource(if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        binding.playPause.contentDescription = getString(if (state.isPlaying) R.string.pause else R.string.play)
        binding.duration.text = Format.duration(state.durationMs)
        modeButtons[state.mode]?.let { if (binding.modes.checkedButtonId != it) binding.modes.check(it) }
        showVolume(state)
        tick()
    }

    private fun showVolume(state: PlayerState) {
        binding.volumeRow.isVisible = state.volumeSlider
        if (volumeDragging) return
        val max = AppVolume.max(state.volumeBoost).toFloat()
        val value = state.appVolume.toFloat().coerceIn(0f, max)
        // valueTo and value must agree at every step.
        if (binding.volume.valueTo != max) {
            binding.volume.value = value.coerceAtMost(minOf(max, binding.volume.valueTo))
            binding.volume.valueTo = max
        }
        if (binding.volume.value != value) binding.volume.value = value
        binding.volumeLabel.text = getString(R.string.percent, value.toInt())
    }

    private fun tick() {
        val state = vm.player.state.value
        val position = state.positionNow()
        binding.position.text = Format.duration(position)
        if (!dragging) {
            binding.seek.value = if (state.durationMs > 0) (position.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
        }
        val remaining = state.timerRemainingNow()
        binding.timer.text = when {
            remaining == null -> getString(R.string.sleep_timer)
            state.timer?.counting == true -> getString(R.string.timer_stops_in, Format.countdown(remaining))
            else -> getString(R.string.timer_paused, Format.countdown(remaining))
        }
        binding.timer.setTextColor(requireContext().getColor(if (remaining != null) R.color.accent else R.color.text_primary))
        binding.timer.iconTint = requireContext().getColorStateList(if (remaining != null) R.color.accent else R.color.text_primary)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
