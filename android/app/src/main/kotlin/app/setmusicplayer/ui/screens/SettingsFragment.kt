package app.setmusicplayer.ui.screens

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.setmusicplayer.R
import app.setmusicplayer.databinding.FragmentSettingsBinding
import app.setmusicplayer.playback.Normalization
import app.setmusicplayer.sync.SyncStatus
import app.setmusicplayer.ui.player.PlayerState
import app.setmusicplayer.ui.MainViewModel
import app.setmusicplayer.ui.common.Dialogs
import app.setmusicplayer.ui.navigator
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Settings (docs/UI.md §3). The first setting turns Google Drive sync on (sign in)
 * or off (sign out, after confirming). While on, it shows how syncing goes.
 * Then the volume settings: the app volume slider (and up to 200%, SEMANTICS §13)
 * and volume normalization (§14). Last, the playlist order's k (§15).
 */
class SettingsFragment : Fragment() {
    private val vm: MainViewModel by activityViewModels { MainViewModel.Factory }
    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    /** Whether sync is on as last shown; the switch always returns to this. */
    private var syncOn = false

    /** Google's account screen, when sign-in needs the user. */
    private val accountScreen = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        vm.signInResult(result.data)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.toolbar.title.setText(R.string.settings_title)
        binding.toolbar.back.isVisible = true
        binding.toolbar.back.setOnClickListener { navigator.back() }
        binding.syncRow.setOnClickListener { binding.syncSwitch.toggle() }
        binding.syncSwitch.setOnCheckedChangeListener { _, checked -> if (checked != syncOn) switched(checked) }
        binding.sliderRow.setOnClickListener { binding.sliderSwitch.toggle() }
        binding.sliderSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked != vm.player.state.value.volumeSlider) vm.player.setVolumeSlider(checked)
        }
        binding.boostRow.setOnClickListener { binding.boostSwitch.toggle() }
        binding.boostSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked != vm.player.state.value.volumeBoost) vm.player.setVolumeBoost(checked)
        }
        binding.normalizationRow.setOnClickListener { chooseNormalization() }
        binding.playlistOrderSlider.setLabelFormatter { rootText(it.toDouble()) }
        binding.playlistOrderSlider.addOnChangeListener { _, value, fromUser ->
            showPlaylistOrder(value.toDouble())
            if (fromUser) vm.setPlaylistSizeRoot(value.toDouble())
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.playlistSizeRoot.collect { k ->
                    if (binding.playlistOrderSlider.value.toDouble() != k) binding.playlistOrderSlider.value = k.toFloat()
                    showPlaylistOrder(k)
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.player.state.collect(::showVolume)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.syncStatus.combine(vm.signingIn) { status, signingIn -> status to signingIn }
                    .collect { (status, signingIn) -> show(status, signingIn) }
            }
        }
    }

    /** The user flipped the switch. It stays where sync really is until sign-in or sign-out happens. */
    private fun switched(on: Boolean) {
        if (on) {
            signIn()
        } else {
            setSwitch(syncOn)
            Dialogs.confirm(requireContext(), getString(R.string.sync_turn_off), getString(R.string.sync_turn_off_confirm), R.string.sync_turn_off) {
                vm.signOut()
            }
        }
    }

    private fun signIn() = vm.signIn { intent -> accountScreen.launch(IntentSenderRequest.Builder(intent).build()) }

    private fun show(status: SyncStatus, signingIn: Boolean) {
        syncOn = status != SyncStatus.Off || signingIn
        setSwitch(syncOn)
        binding.syncPanel.isVisible = syncOn
        if (!syncOn) return
        binding.status.setText(
            when (status) {
                SyncStatus.Off -> R.string.sync_signing_in
                SyncStatus.Running -> R.string.sync_running
                is SyncStatus.Idle -> R.string.sync_idle
                is SyncStatus.Failed -> R.string.sync_failed
                SyncStatus.NeedsSignIn -> R.string.sync_needs_sign_in
                SyncStatus.NeedsAppUpdate -> R.string.sync_needs_update
            },
        )
        binding.detail.text = when (status) {
            is SyncStatus.Idle -> lastSync(status.lastSuccess)
            is SyncStatus.Failed -> getString(R.string.sync_failed_detail, status.reason)
            SyncStatus.NeedsSignIn -> getString(R.string.sync_needs_sign_in_detail)
            else -> ""
        }
        binding.detail.isVisible = binding.detail.text.isNotEmpty()
        val needsSignIn = status == SyncStatus.NeedsSignIn
        binding.action.isVisible = status != SyncStatus.Off
        binding.action.setText(if (needsSignIn) R.string.sync_sign_in else R.string.sync_now)
        binding.action.isEnabled = status != SyncStatus.Running
        binding.action.setOnClickListener { if (needsSignIn) signIn() else vm.syncNow() }
    }

    private fun showVolume(state: PlayerState) {
        if (binding.sliderSwitch.isChecked != state.volumeSlider) binding.sliderSwitch.isChecked = state.volumeSlider
        binding.boostRow.isVisible = state.volumeSlider
        if (binding.boostSwitch.isChecked != state.volumeBoost) binding.boostSwitch.isChecked = state.volumeBoost
        binding.normalizationValue.setText(NORMALIZATION_NAMES.getValue(state.normalization))
    }

    private fun showPlaylistOrder(k: Double) {
        binding.playlistOrderValue.text = when (k) {
            1.0 -> getString(R.string.playlist_order_1)
            2.0 -> getString(R.string.playlist_order_2)
            3.0 -> getString(R.string.playlist_order_3)
            else -> getString(R.string.playlist_order_k, rootText(k))
        }
    }

    /** k as written: "4", "1.5". */
    private fun rootText(k: Double): String = if (k % 1.0 == 0.0) k.toInt().toString() else k.toString()

    private fun chooseNormalization() {
        val modes = Normalization.entries
        val names = modes.map { getString(NORMALIZATION_NAMES.getValue(it)) }
        Dialogs.choose(requireContext(), R.string.normalization_title, names, modes.indexOf(vm.player.state.value.normalization)) {
            vm.player.setNormalization(modes[it])
        }
    }

    private fun setSwitch(on: Boolean) {
        if (binding.syncSwitch.isChecked != on) binding.syncSwitch.isChecked = on
    }

    private fun lastSync(at: Long): String =
        if (at == 0L) {
            getString(R.string.sync_never)
        } else {
            getString(R.string.sync_last, DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS))
        }

    private companion object {
        val NORMALIZATION_NAMES = mapOf(
            Normalization.OFF to R.string.normalization_off,
            Normalization.LOUDNESS to R.string.normalization_loudness,
            Normalization.PEAK to R.string.normalization_peak,
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
