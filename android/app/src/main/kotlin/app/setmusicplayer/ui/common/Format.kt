package app.setmusicplayer.ui.common

import android.content.Context
import app.setmusicplayer.R
import app.setmusicplayer.core.CommandError
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.library.PlaylistItem
import app.setmusicplayer.library.SongItem
import app.setmusicplayer.core.PlaylistKind
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** Text formatting shared by all screens. */
object Format {
    /** 205000 → "3:25"; an hour or more → "1:02:03". */
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total / 60) % 60
        val s = total % 60
        return if (h > 0) "$h:${pad(m)}:${pad(s)}" else "$m:${pad(s)}"
    }

    /** Sleep timer countdown, rounded up so it never shows 0:00 before it fires. */
    fun countdown(ms: Long): String = duration(((ms + 999) / 1000) * 1000)

    private fun pad(n: Long) = if (n < 10) "0$n" else "$n"

    /** "Artist · 3:25", or just the duration if the artist is unknown. */
    fun songSubtitle(song: SongItem): String {
        val time = if (song.durationMs > 0) duration(song.durationMs) else ""
        return listOf(song.artist, time).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    fun playlistSubtitle(context: Context, p: PlaylistItem): String =
        if (p.broken) context.getString(R.string.playlist_broken)
        else context.resources.getQuantityString(R.plurals.song_count, p.songCount, p.songCount)

    /** A user-facing message for a command error (SEMANTICS §6 codes). */
    fun error(context: Context, error: CommandError, catalog: Catalog?): String = when (error.code) {
        "blank_name" -> context.getString(R.string.error_blank_name)
        "not_found" -> context.getString(R.string.error_not_found)
        "invalid_expression" -> {
            val ref = error.detail["ref"]?.jsonPrimitive?.content
            when (error.detail["reason"]?.jsonPrimitive?.content) {
                "too_few_args" -> context.getString(R.string.error_too_few_args)
                "cycle" -> context.getString(R.string.error_cycle, ref?.let { catalog?.playlist(it)?.name } ?: "?")
                else -> context.getString(R.string.error_unknown_ref)
            }
        }
        "in_use" -> {
            val names = error.detail["playlists"]?.jsonArray
                ?.map { id -> catalog?.playlist(id.jsonPrimitive.content)?.name ?: id.jsonPrimitive.content }
                .orEmpty()
            context.getString(R.string.playlist_in_use_message, names.joinToString(", "))
        }
        else -> context.getString(R.string.error_generic, error.code)
    }
}

/** Row builders, so every screen shows songs and playlists the same way. */
object Rows {
    fun song(
        song: SongItem,
        actions: List<RowAction> = emptyList(),
        checked: Boolean? = null,
        draggable: Boolean = false,
        playing: Boolean = false,
    ) = Row(
        id = song.id,
        icon = R.drawable.ic_song,
        title = song.title,
        subtitle = Format.songSubtitle(song),
        isNew = song.isNew,
        checked = checked,
        actions = actions,
        draggable = draggable,
        playing = playing,
        coverSongId = song.id,
    )

    fun playlist(context: Context, p: PlaylistItem, actions: List<RowAction> = emptyList()) = Row(
        id = p.id,
        icon = when {
            p.broken -> R.drawable.ic_warning
            p.kind == PlaylistKind.DYNAMIC -> R.drawable.ic_set
            else -> R.drawable.ic_playlist
        },
        iconTint = if (p.broken) R.color.warning else R.color.text_secondary,
        title = p.name,
        subtitle = Format.playlistSubtitle(context, p),
        actions = actions,
    )
}
