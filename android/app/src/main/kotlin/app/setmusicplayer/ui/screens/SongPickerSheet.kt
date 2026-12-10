package app.setmusicplayer.ui.screens

import android.os.Bundle
import androidx.core.view.isVisible
import app.setmusicplayer.R
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.search
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.PickerSheet
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.Rows
import kotlinx.coroutines.flow.collectLatest
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Picks songs to add to a playlist: All songs, then New files (labelled
 * "new"). Songs already in the playlist are left out.
 */
class SongPickerSheet : PickerSheet() {
    private val playlistId: String get() = requireArguments().getString(ARG_ID)!!

    override fun setUp() {
        binding.title.setText(R.string.pick_songs_title)
        binding.confirm.isVisible = true
        binding.confirm.setOnClickListener {
            val chosen = selection.value
            if (chosen.isNotEmpty()) vm.addSongs(playlistId, chosen)
            dismiss()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            selection.collectLatest { chosen ->
                binding.confirm.text = getString(R.string.add_count, chosen.size)
                binding.confirm.isEnabled = chosen.isNotEmpty()
            }
        }
    }

    override fun content(catalog: Catalog, query: String, selection: Set<String>): ListContent {
        val members = catalog.view.memberIds(playlistId).toHashSet()
        val songs = (catalog.allSongs + catalog.newSongs).filter { it.id !in members }.search(query)
        return ListContent(
            rows = songs.map { Rows.song(it, checked = it.id in selection) },
            emptyText = appContext.getString(if (query.isBlank()) R.string.empty_all_songs else R.string.no_results),
        )
    }

    override fun onRowClick(row: Row) {
        selection.value = if (row.id in selection.value) selection.value - row.id else selection.value + row.id
    }

    companion object {
        private const val ARG_ID = "playlist"

        fun newInstance(playlistId: String) = SongPickerSheet().apply { arguments = Bundle().apply { putString(ARG_ID, playlistId) } }
    }
}
