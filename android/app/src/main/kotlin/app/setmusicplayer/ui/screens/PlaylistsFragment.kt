package app.setmusicplayer.ui.screens

import android.view.View
import androidx.core.view.isVisible
import app.setmusicplayer.R
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.searchPlaylists
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.ListScreen
import app.setmusicplayer.ui.common.PlaylistActions
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.RowAction
import app.setmusicplayer.ui.common.RowActions
import app.setmusicplayer.ui.common.Rows
import app.setmusicplayer.ui.navigator

/** Tab: every playlist, sorted by name (docs/UI.md §3). */
class PlaylistsFragment : ListScreen() {
    override fun setUp() {
        binding.toolbar.title.setText(R.string.tab_playlists)
        binding.fab.isVisible = true
        binding.fab.setOnClickListener { PlaylistActions.createAny(this, vm) }
    }

    override fun content(catalog: Catalog, query: String, playing: String?) = ListContent(
        rows = catalog.playlists.searchPlaylists(query).map { Rows.playlist(appContext, it, listOf(RowActions.MORE)) },
        emptyText = emptyText(query, R.string.empty_playlists),
    )

    override fun onRowClick(row: Row) = navigator.openPlaylist(row.id)

    override fun onRowAction(row: Row, action: RowAction, anchor: View) {
        PlaylistActions.showMenu(this, vm, row.id, anchor)
    }
}
