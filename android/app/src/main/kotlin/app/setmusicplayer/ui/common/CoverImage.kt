package app.setmusicplayer.ui.common

import android.widget.ImageView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import app.setmusicplayer.App
import app.setmusicplayer.R

/**
 * Shows the cover of [songId] in this image view, or the tinted [icon] while it
 * loads and when the song has none (or [songId] is null). The view keeps its
 * background shape, which also rounds the cover's corners.
 */
fun ImageView.showCover(songId: String?, @DrawableRes icon: Int, @ColorRes tint: Int) {
    val padding = getTag(R.id.tag_cover_padding) as Int? ?: paddingLeft.also { setTag(R.id.tag_cover_padding, it) }
    setTag(R.id.tag_cover_song, songId)
    fun showIcon() {
        setImageResource(icon)
        imageTintList = ContextCompat.getColorStateList(context, tint)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(padding, padding, padding, padding)
    }
    if (songId == null) return showIcon()
    var answered = false
    covers().load(songId, maxOf(layoutParams?.width ?: 0, 1)) { bitmap ->
        answered = true
        if (getTag(R.id.tag_cover_song) != songId) return@load
        if (bitmap == null) return@load showIcon()
        setImageBitmap(bitmap)
        imageTintList = null
        scaleType = ImageView.ScaleType.CENTER_CROP
        setPadding(0, 0, 0, 0)
        clipToOutline = true
    }
    if (!answered) showIcon()
}

private fun ImageView.covers() = (context.applicationContext as App).container.covers
