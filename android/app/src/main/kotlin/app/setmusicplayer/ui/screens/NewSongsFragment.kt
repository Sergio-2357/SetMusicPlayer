package app.setmusicplayer.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.setmusicplayer.R
import app.setmusicplayer.data.media.audioPermission
import app.setmusicplayer.data.media.hasAudioPermission
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.NEW_LIST
import app.setmusicplayer.library.ScanProgress
import app.setmusicplayer.library.search
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.ListScreen
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.RowAction
import app.setmusicplayer.ui.common.RowActions
import app.setmusicplayer.ui.common.Rows
import app.setmusicplayer.ui.common.SongActions
import kotlinx.coroutines.launch

/**
 * Tab: audio files found on the phone that aren't songs yet, newest first.
 * Tap plays it, `+` adds it to a playlist (marking it), `✓` adds it to All songs only.
 */
class NewSongsFragment : ListScreen() {
    /** Set after the user refused: Android won't ask again, so the button opens settings. */
    private var askedOnce = false

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askedOnce = true
        if (granted) vm.requestScan() else updatePermissionCard()
    }

    override fun setUp() {
        binding.toolbar.title.setText(R.string.tab_new)
        binding.permissionButton.setOnClickListener {
            val canAsk = !askedOnce || shouldShowRequestPermissionRationale(audioPermission)
            if (canAsk) {
                permissionRequest.launch(audioPermission)
            } else {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", requireContext().packageName, null)))
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.scanProgress.collect(::showProgress)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionCard()
    }

    private fun updatePermissionCard() {
        val granted = hasAudioPermission(requireContext())
        binding.permissionCard.isVisible = !granted
        val canAsk = !askedOnce || shouldShowRequestPermissionRationale(audioPermission)
        binding.permissionButton.setText(if (canAsk) R.string.permission_button else R.string.permission_settings)
    }

    private fun showProgress(progress: ScanProgress) {
        binding.progress.isVisible = progress.running && progress.total > 0
        binding.progress.text = getString(R.string.scan_progress, progress.done, progress.total)
        if (!progress.permissionGranted) updatePermissionCard()
    }

    override fun content(catalog: Catalog, query: String, playing: String?) = ListContent(
        rows = catalog.newSongs.search(query).map {
            Rows.song(it, listOf(RowActions.ADD_TO_PLAYLIST, RowActions.ADD_TO_LIBRARY), playing = it.id == playing)
        },
        // Without access the permission card explains why the list is empty.
        emptyText = if (hasAudioPermission(appContext)) emptyText(query, R.string.empty_new) else "",
    )

    /** Tapping a file plays it (and then the other New files) to try it before adding it. */
    override fun onRowClick(row: Row) = vm.play(NEW_LIST, row.id)

    override fun onRowAction(row: Row, action: RowAction, anchor: View) {
        when (action) {
            RowActions.ADD_TO_PLAYLIST -> SongActions.addToPlaylist(this, row.id)
            RowActions.ADD_TO_LIBRARY -> vm.addToLibrary(row.id)
        }
    }
}
