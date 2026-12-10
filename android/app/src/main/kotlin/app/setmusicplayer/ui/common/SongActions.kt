package app.setmusicplayer.ui.common

import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import app.setmusicplayer.R
import app.setmusicplayer.ui.MainViewModel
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

    fun showMenu(fragment: Fragment, vm: MainViewModel, playlistId: String, anchor: View, onDeleted: () -> Unit = {}) {
        PopupMenu(fragment.requireContext(), anchor).apply {
            menu.add(0, 1, 0, R.string.rename)
            menu.add(0, 2, 1, R.string.delete)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> rename(fragment, vm, playlistId)
                    2 -> delete(fragment, vm, playlistId, onDeleted)
                }
                true
            }
            show()
        }
    }
}
