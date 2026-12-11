package app.setmusicplayer.ui

import androidx.fragment.app.Fragment

/** Screen-to-screen navigation, implemented by [MainActivity]. */
interface Navigator {
    fun openPlaylist(playlistId: String)
    fun openPlayer()

    /** The dynamic playlist editor; [playlistId] null creates a new one. */
    fun openDynamicEditor(playlistId: String?)
    fun openSettings()

    fun back()
}

val Fragment.navigator: Navigator get() = requireActivity() as Navigator
