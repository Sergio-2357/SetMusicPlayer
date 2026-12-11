package app.setmusicplayer.ui.screens

import android.view.View
import android.os.Bundle
import androidx.core.view.isVisible
import app.setmusicplayer.R
import app.setmusicplayer.core.PlaylistKind
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.search
import app.setmusicplayer.ui.common.ListContent
import app.setmusicplayer.ui.common.ListScreen
import app.setmusicplayer.ui.common.PlaylistActions
import app.setmusicplayer.ui.common.Row
import app.setmusicplayer.ui.common.RowAction
import app.setmusicplayer.ui.common.RowActions
import app.setmusicplayer.ui.common.Rows
import app.setmusicplayer.ui.common.SetFormula
import app.setmusicplayer.ui.navigator

/**
 * One playlist's songs in order. Normal playlists can be reordered by the drag
 * handle (not while searching) and songs added or removed.
 */
class PlaylistFragment : ListScreen() {
    private val playlistId: String get() = requireArguments().getString(ARG_ID)!!

    override fun setUp() {
        binding.toolbar.back.isVisible = true
        binding.toolbar.back.setOnClickListener { navigator.back() }
        binding.toolbar.more.isVisible = true
        binding.toolbar.more.setOnClickListener { anchor ->
            PlaylistActions.showMenu(this, vm, playlistId, anchor, onDeleted = { navigator.back() }) { newId ->
                // The dynamic playlist is gone: show the normal one that replaced it.
                navigator.back()
                navigator.openPlaylist(newId)
            }
        }
        binding.headerButtons.isVisible = true
        binding.playButton.isVisible = true
        binding.playButton.setOnClickListener { vm.play(playlistId) }
        binding.headerButton.setText(R.string.add_songs)
        binding.headerButton.setOnClickListener {
            SongPickerSheet.newInstance(playlistId).show(childFragmentManager, "song-picker")
        }
        adapter.enableDrag(binding.list) { row, toIndex -> vm.moveSong(playlistId, row.id, toIndex) }
    }

    override fun content(catalog: Catalog, query: String, playing: String?): ListContent {
        val playlist = catalog.playlist(playlistId)
            ?: return ListContent(emptyList(), appContext.getString(R.string.playlist_gone))
        val isStatic = playlist.kind == PlaylistKind.STATIC
        val songs = catalog.playlistSongs(playlistId)
        val reorderable = isStatic && query.isBlank()
        val actions = if (isStatic) listOf(RowActions.MORE) else emptyList()
        return ListContent(
            rows = songs.search(query).map { Rows.song(it, actions, draggable = reorderable, playing = it.id == playing) },
            emptyText = when {
                query.isNotBlank() -> appContext.getString(R.string.no_results)
                isStatic -> appContext.getString(R.string.empty_playlist)
                else -> appContext.getString(R.string.empty_dynamic_playlist)
            },
        )
    }

    override fun onCatalog(catalog: Catalog) {
        val playlist = catalog.playlist(playlistId)
        binding.toolbar.title.text = playlist?.name.orEmpty()
        binding.toolbar.more.isVisible = playlist != null
        binding.headerButton.isVisible = playlist?.kind == PlaylistKind.STATIC
        binding.playButton.isEnabled = playlist != null && playlist.songCount > 0
        // Dynamic playlists show what they are made of (or why they can't be calculated).
        val dynamic = playlist?.kind == PlaylistKind.DYNAMIC
        binding.progress.isVisible = dynamic
        if (dynamic) {
            binding.progress.text = if (playlist.broken) getString(R.string.playlist_broken_detail)
            else SetFormula.describe(requireContext(), catalog, catalog.view.playlists[playlistId]?.expr)
            binding.progress.setTextColor(requireContext().getColor(if (playlist.broken) R.color.warning else R.color.text_secondary))
        }
    }

    /** Tapping a song plays the playlist from it. */
    override fun onRowClick(row: Row) = vm.play(playlistId, row.id)

    override fun onRowAction(row: Row, action: RowAction, anchor: View) {
        androidx.appcompat.widget.PopupMenu(requireContext(), anchor).apply {
            menu.add(R.string.remove_from_playlist)
            setOnMenuItemClickListener {
                vm.removeSong(playlistId, row.id)
                true
            }
            show()
        }
    }

    companion object {
        private const val ARG_ID = "playlist"

        fun newInstance(playlistId: String) = PlaylistFragment().apply { arguments = Bundle().apply { putString(ARG_ID, playlistId) } }
    }
}
