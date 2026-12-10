package app.setmusicplayer.ui.screens

import android.os.Bundle
import app.setmusicplayer.R
import app.setmusicplayer.core.PlaylistKind
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.searchPlaylists
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.PickerSheet
import app.setmusicplayer.ui.common.PlaylistActions
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.Rows

/** Picks the normal playlist to add one song to; "New playlist" comes first. */
class PlaylistPickerSheet : PickerSheet() {
    private val songId: String get() = requireArguments().getString(ARG_SONG)!!

    override fun setUp() {
        binding.title.setText(R.string.pick_playlist_title)
    }

    override fun content(catalog: Catalog, query: String, selection: Set<String>): ListContent {
        val playlists = catalog.playlists.filter { it.kind == PlaylistKind.STATIC }.searchPlaylists(query)
        val newRow = Row(NEW_PLAYLIST, R.drawable.ic_add, appContext.getString(R.string.new_playlist), "", iconTint = R.color.accent)
        return ListContent(
            rows = listOf(newRow) + playlists.map { Rows.playlist(appContext, it) },
            emptyText = "",
        )
    }

    override fun onRowClick(row: Row) {
        if (row.id == NEW_PLAYLIST) {
            // The dialog outlives this sheet, so it is shown from the parent screen.
            val parent = requireParentFragment()
            dismiss()
            PlaylistActions.create(parent, vm, listOf(songId))
        } else {
            vm.addSongs(row.id, listOf(songId))
            dismiss()
        }
    }

    companion object {
        private const val ARG_SONG = "song"
        private const val NEW_PLAYLIST = "\u0000new"

        fun newInstance(songId: String) = PlaylistPickerSheet().apply { arguments = Bundle().apply { putString(ARG_SONG, songId) } }
    }
}
