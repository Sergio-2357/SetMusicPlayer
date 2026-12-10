package app.setmusicplayer.ui.screens

import android.view.View
import androidx.core.view.isVisible
import app.setmusicplayer.R
import app.setmusicplayer.core.Ids
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.search
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.ListScreen
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.RowAction
import app.setmusicplayer.ui.common.RowActions
import app.setmusicplayer.ui.common.Rows
import app.setmusicplayer.ui.common.SongActions

/** Tab: every marked song, newest first (docs/UI.md §3). */
class AllSongsFragment : ListScreen() {
    override fun setUp() {
        binding.toolbar.title.setText(R.string.tab_all_songs)
        binding.headerButtons.isVisible = true
        binding.playButton.isVisible = true
        binding.playButton.setOnClickListener { vm.play(Ids.ALL) }
    }

    override fun content(catalog: Catalog, query: String, playing: String?) = ListContent(
        rows = catalog.allSongs.search(query).map { Rows.song(it, listOf(RowActions.MORE), playing = it.id == playing) },
        emptyText = emptyText(query, R.string.empty_all_songs),
    )

    /** Tapping a song plays All songs from it. */
    override fun onRowClick(row: Row) = vm.play(Ids.ALL, row.id)

    override fun onCatalog(catalog: Catalog) {
        binding.playButton.isEnabled = catalog.allSongs.isNotEmpty()
    }

    override fun onRowAction(row: Row, action: RowAction, anchor: View) {
        SongActions.showLibraryMenu(this, vm, row.id, anchor)
    }
}
