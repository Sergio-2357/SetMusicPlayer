package app.setmusicplayer.ui.common

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.setmusicplayer.R

/** A trailing icon button on a row. [id] tells the screen which one was tapped. */
data class RowAction(val id: Int, @DrawableRes val icon: Int, @StringRes val label: Int)

/**
 * One list row, as plain data. Every list and picker shows these, so all
 * screens look alike (and like the PC page, which renders the same row).
 */
data class Row(
    val id: String,
    @DrawableRes val icon: Int,
    val title: String,
    val subtitle: String,
    @ColorRes val iconTint: Int = R.color.text_secondary,
    /** Shows the "new" label next to the title. */
    val isNew: Boolean = false,
    /** Non-null in pickers: whether the row is selected. */
    val checked: Boolean? = null,
    val actions: List<RowAction> = emptyList(),
    val draggable: Boolean = false,
    /** The song playing now: shown in the accent color. */
    val playing: Boolean = false,
    /** Song rows: shows this song's cover in place of [icon] when it has one. */
    val coverSongId: String? = null,
)

object RowActions {
    val MORE = RowAction(1, R.drawable.ic_more_vert, R.string.more)
    val ADD_TO_PLAYLIST = RowAction(2, R.drawable.ic_playlist_add, R.string.add_to_playlist)
    val ADD_TO_LIBRARY = RowAction(3, R.drawable.ic_check, R.string.add_to_library)
}
