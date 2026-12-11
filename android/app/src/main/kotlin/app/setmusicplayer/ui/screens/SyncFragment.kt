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
import app.setmusicplayer.databinding.FragmentSyncBinding
import app.setmusicplayer.sync.SyncStatus
import app.setmusicplayer.ui.MainViewModel
import app.setmusicplayer.ui.common.Dialogs
import app.setmusicplayer.ui.navigator
import kotlinx.coroutines.launch

/** Google Drive sync: sign in, see how syncing goes, sync now, sign out (docs/UI.md §3). */
class SyncFragment : Fragment() {
    private val vm: MainViewModel by activityViewModels { MainViewModel.Factory }
    private var _binding: FragmentSyncBinding? = null
    private val binding get() = _binding!!

    /** Google's account screen, when sign-in needs the user. */
    private val accountScreen = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        vm.signInResult(result.data)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSyncBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.toolbar.title.setText(R.string.sync_title)
        binding.toolbar.back.isVisible = true
        binding.toolbar.back.setOnClickListener { navigator.back() }
        binding.signOut.setOnClickListener {
            Dialogs.confirm(requireContext(), getString(R.string.sync_sign_out), getString(R.string.sync_sign_out_confirm), R.string.sync_sign_out) { vm.signOut() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.syncStatus.collect(::show) }
        }
    }

    private fun show(status: SyncStatus) {
        val signedIn = status != SyncStatus.Off
        binding.status.setText(
            when (status) {
                SyncStatus.Off -> R.string.sync_off
                SyncStatus.Running -> R.string.sync_running
                is SyncStatus.Idle -> R.string.sync_idle
                is SyncStatus.Failed -> R.string.sync_failed
                SyncStatus.NeedsSignIn -> R.string.sync_needs_sign_in
                SyncStatus.NeedsAppUpdate -> R.string.sync_needs_update
            },
        )
        binding.detail.text = when (status) {
            SyncStatus.Off -> getString(R.string.sync_off_detail)
            is SyncStatus.Idle -> lastSync(status.lastSuccess)
            is SyncStatus.Failed -> getString(R.string.sync_failed_detail, status.reason)
            SyncStatus.NeedsSignIn -> getString(R.string.sync_needs_sign_in_detail)
            else -> ""
        }
        binding.detail.isVisible = binding.detail.text.isNotEmpty()
        val needsSignIn = status == SyncStatus.Off || status == SyncStatus.NeedsSignIn
        binding.action.setText(if (needsSignIn) R.string.sync_sign_in else R.string.sync_now)
        binding.action.isEnabled = status != SyncStatus.Running
        binding.action.setOnClickListener {
            if (needsSignIn) {
                vm.signIn { intent -> accountScreen.launch(IntentSenderRequest.Builder(intent).build()) }
            } else {
                vm.syncNow()
            }
        }
        binding.signOut.isVisible = signedIn
    }

    private fun lastSync(at: Long): String =
        if (at == 0L) {
            getString(R.string.sync_never)
        } else {
            getString(R.string.sync_last, DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS))
        }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
