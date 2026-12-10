package app.setmusicplayer.ui

import androidx.fragment.app.Fragment

/** Screen-to-screen navigation, implemented by [MainActivity]. */
interface Navigator {
    fun openPlaylist(playlistId: String)
    fun openPlayer()
    fun back()
}

val Fragment.navigator: Navigator get() = requireActivity() as Navigator
