package app.setmusicplayer.ui.common

import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import app.setmusicplayer.R
import app.setmusicplayer.ui.MainViewModel
import app.setmusicplayer.ui.navigator
import app.setmusicplayer.ui.screens.PlaylistPickerSheet

/** Song actions offered on several screens, so they behave the same everywhere. */
object SongActions {
    fun addToPlaylist(fragment: Fragment, songId: String) {
        PlaylistPickerSheet.newInstance(songId).show(fragment.childFragmentManager, "playlist-picker")
    }

    /** Asks first, always (the user's requirement): unmarking reaches every device. */
    fun deleteFromLibrary(fragment: Fragment, vm: MainViewModel, songId: String) {
        val context = fragment.requireContext()
        val title = vm.catalog.value?.song(songId)?.title ?: return
        Dialogs.confirm(
            context,
            context.getString(R.string.delete_song_title),
            context.getString(R.string.delete_song_message, title),
            R.string.delete,
        ) { vm.deleteFromLibrary(songId) }
    }

    /** The ⋮ menu of a song in All songs. */
    fun showLibraryMenu(fragment: Fragment, vm: MainViewModel, songId: String, anchor: View) {
        PopupMenu(fragment.requireContext(), anchor).apply {
            menu.add(0, 1, 0, R.string.add_to_playlist)
            menu.add(0, 2, 1, R.string.delete_from_library)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> addToPlaylist(fragment, songId)
                    2 -> deleteFromLibrary(fragment, vm, songId)
                }
                true
            }
            show()
        }
    }
}

/** Playlist actions shared by the Playlists tab and the playlist screen. */
object PlaylistActions {
    /** The + on the Playlists tab: a normal playlist, or a dynamic one made from other playlists. */
    fun createAny(fragment: Fragment, vm: MainViewModel) {
        val context = fragment.requireContext()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(R.string.new_playlist_kind_title)
            .setItems(arrayOf(context.getString(R.string.kind_static), context.getString(R.string.kind_dynamic))) { _, which ->
                if (which == 0) create(fragment, vm) else fragment.navigator.openDynamicEditor(null)
            }
            .show()
    }

    fun create(fragment: Fragment, vm: MainViewModel, songIds: Collection<String> = emptyList()) {
        Dialogs.name(fragment.requireContext(), R.string.new_playlist, R.string.create) { vm.createPlaylist(it, songIds) }
    }

    fun rename(fragment: Fragment, vm: MainViewModel, playlistId: String) {
        val current = vm.catalog.value?.playlist(playlistId)?.name ?: return
        Dialogs.name(fragment.requireContext(), R.string.rename_playlist, R.string.save, current) { vm.renamePlaylist(playlistId, it) }
    }

    /**
     * Asks first. If dynamic playlists are built from this one, says which and
     * deletes nothing (SEMANTICS §6 `in_use`). [onDeleted] runs after confirming.
     */
    fun delete(fragment: Fragment, vm: MainViewModel, playlistId: String, onDeleted: () -> Unit = {}) {
        val context = fragment.requireContext()
        val catalog = vm.catalog.value ?: return
        val name = catalog.playlist(playlistId)?.name ?: return
        val users = catalog.view.referrers(playlistId).mapNotNull { catalog.playlist(it)?.name }
        if (users.isNotEmpty()) {
            Dialogs.info(
                context,
                context.getString(R.string.playlist_in_use_title, name),
                context.getString(R.string.playlist_in_use_message, users.joinToString(", ")),
            )
            return
        }
        Dialogs.confirm(
            context,
            context.getString(R.string.delete_playlist_title),
            context.getString(R.string.delete_playlist_message, name),
            R.string.delete,
        ) {
            vm.deletePlaylist(playlistId)
            onDeleted()
        }
    }

    /**
     * Turns a dynamic playlist into a normal one with the songs it has now (asks
     * first). Like delete, refused while other dynamic playlists are built from it.
     * [onDone] gets the new playlist's id.
     */
    fun materialize(fragment: Fragment, vm: MainViewModel, playlistId: String, onDone: (String) -> Unit = {}) {
        val context = fragment.requireContext()
        val catalog = vm.catalog.value ?: return
        val playlist = catalog.playlist(playlistId) ?: return
        val users = catalog.view.referrers(playlistId).mapNotNull { catalog.playlist(it)?.name }
        if (users.isNotEmpty()) {
            Dialogs.info(
                context,
                context.getString(R.string.materialize_in_use_title, playlist.name),
                context.getString(R.string.playlist_in_use_message, users.joinToString(", ")),
            )
            return
        }
        Dialogs.confirm(
            context,
            context.getString(R.string.materialize_title),
            context.getString(R.string.materialize_message, playlist.name),
            R.string.materialize_confirm,
        ) { vm.materializePlaylist(playlistId, onDone) }
    }

    /** [onDeleted] runs when the playlist is gone (deleted, or replaced by a normal one with [onReplaced]). */
    fun showMenu(
        fragment: Fragment,
        vm: MainViewModel,
        playlistId: String,
        anchor: View,
        onDeleted: () -> Unit = {},
        onReplaced: (String) -> Unit = {},
    ) {
        val dynamic = vm.catalog.value?.playlist(playlistId)?.kind == app.setmusicplayer.core.PlaylistKind.DYNAMIC
        PopupMenu(fragment.requireContext(), anchor).apply {
            if (dynamic) menu.add(0, 3, 0, R.string.edit_sets)
            if (dynamic) menu.add(0, 4, 0, R.string.materialize_menu)
            menu.add(0, 1, 1, R.string.rename)
            menu.add(0, 2, 2, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> rename(fragment, vm, playlistId)
                    2 -> delete(fragment, vm, playlistId, onDeleted)
                    3 -> fragment.navigator.openDynamicEditor(playlistId)
                    4 -> materialize(fragment, vm, playlistId, onReplaced)
                }
                true
            }
            show()
        }
    }
}
