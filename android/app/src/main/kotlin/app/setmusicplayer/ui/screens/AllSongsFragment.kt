package app.setmusicplayer.ui.screens

import android.view.View
import app.setmusicplayer.R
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
    // Tapping a song plays it from milestone 3 on.
    override val rowsClickable = false

    override fun setUp() {
        binding.toolbar.title.setText(R.string.tab_all_songs)
    }

    override fun content(catalog: Catalog, query: String) = ListContent(
        rows = catalog.allSongs.search(query).map { Rows.song(it, listOf(RowActions.MORE)) },
        emptyText = emptyText(query, R.string.empty_all_songs),
    )

    override fun onRowAction(row: Row, action: RowAction, anchor: View) {
        SongActions.showLibraryMenu(this, vm, row.id, anchor)
    }
}
