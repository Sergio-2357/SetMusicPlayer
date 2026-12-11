package app.setmusicplayer.core

import kotlinx.serialization.json.JsonObject

/*
 * Data model (FORMAT §3–6). Registers, metadata, expressions and ops are
 * immutable. Records and LibraryState are mutable, but only Merge mutates them.
 */

data class Register<out T>(val v: T, val c: String)

data class SongMeta(
    val title: String,
    val artist: String,
    val durationMs: Long,
    val ext: String,
    val originalName: String,
    /** Unknown fields from newer app versions, preserved as-is. */
    val extra: JsonObject = JsonObject(emptyMap()),
)

enum class PlaylistKind(val json: String) {
    STATIC("static"),
    DYNAMIC("dynamic");

    companion object {
        fun fromJson(value: String): PlaylistKind? = entries.firstOrNull { it.json == value }
    }
}

object SetOperators {
    const val UNION = "union"
    const val INTERSECTION = "intersection"
    const val DIFFERENCE = "difference"
    const val SYMMETRIC_DIFFERENCE = "symmetric_difference"
    val ALL: List<String> = listOf(UNION, INTERSECTION, DIFFERENCE, SYMMETRIC_DIFFERENCE)
}

sealed interface Expr {
    data class Ref(val id: String) : Expr

    /** [op] is kept as a string so unknown operators from newer versions survive a round trip. */
    data class SetOp(val op: String, val args: List<Expr>) : Expr

    /** All playlist ids referenced, in order of appearance. */
    fun refs(): List<String> = when (this) {
        is Ref -> listOf(id)
        is SetOp -> args.flatMap { it.refs() }
    }
}

class SongRecord(
    var meta: Register<SongMeta>? = null,
    var marked: Register<Boolean>? = null,
    var unmarkedAt: String? = null,
    /** A title chosen in the app (song.rename); overrides meta.title. */
    var title: Register<String>? = null,
)

class Member(
    var inReg: Register<Boolean>? = null,
    var pos: Register<String>? = null,
)

class PlaylistRecord(
    var kind: PlaylistKind? = null,
    var createdAt: String? = null,
    var name: Register<String>? = null,
    var deleted: Register<Boolean>? = null,
    var expr: Register<Expr?>? = null,
    val members: MutableMap<String, Member> = LinkedHashMap(),
)

class LibraryState(
    val songs: MutableMap<String, SongRecord> = LinkedHashMap(),
    val playlists: MutableMap<String, PlaylistRecord> = LinkedHashMap(),
)

/** A change to the library (FORMAT §6). [c] is its HLC. */
sealed interface Op {
    val c: String
    val type: String

    data class SongMark(override val c: String, val song: String, val meta: SongMeta) : Op {
        override val type: String get() = "song.mark"
    }

    data class SongUnmark(override val c: String, val song: String) : Op {
        override val type: String get() = "song.unmark"
    }

    data class SongRename(override val c: String, val song: String, val title: String) : Op {
        override val type: String get() = "song.rename"
    }

    data class PlaylistCreate(
        override val c: String,
        val pl: String,
        val kind: PlaylistKind,
        val name: String,
        val expr: Expr? = null,
    ) : Op {
        override val type: String get() = "playlist.create"
    }

    data class PlaylistRename(override val c: String, val pl: String, val name: String) : Op {
        override val type: String get() = "playlist.rename"
    }

    data class PlaylistDelete(override val c: String, val pl: String) : Op {
        override val type: String get() = "playlist.delete"
    }

    data class PlaylistSetExpression(override val c: String, val pl: String, val expr: Expr) : Op {
        override val type: String get() = "playlist.setExpression"
    }

    data class PlaylistAddSong(override val c: String, val pl: String, val song: String, val pos: String) : Op {
        override val type: String get() = "playlist.addSong"
    }

    data class PlaylistRemoveSong(override val c: String, val pl: String, val song: String) : Op {
        override val type: String get() = "playlist.removeSong"
    }

    data class PlaylistMoveSong(override val c: String, val pl: String, val song: String, val pos: String) : Op {
        override val type: String get() = "playlist.moveSong"
    }
}
