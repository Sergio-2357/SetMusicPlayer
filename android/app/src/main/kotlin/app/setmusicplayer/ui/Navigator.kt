package app.setmusicplayer.ui

import androidx.fragment.app.Fragment

/** Screen-to-screen navigation, implemented by [MainActivity]. */
interface Navigator {
    fun openPlaylist(playlistId: String)
    fun openPlayer()

    /** The dynamic playlist editor; [playlistId] null creates a new one. */
    fun openDynamicEditor(playlistId: String?)

    /** The set editor in play-only mode: play a combination without saving it. */
    fun openPlayCombination()
    fun openSettings()

    fun back()
}

val Fragment.navigator: Navigator get() = requireActivity() as Navigator
