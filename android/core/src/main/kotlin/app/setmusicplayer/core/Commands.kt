package app.setmusicplayer.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** User intents (SEMANTICS §6). Executed by [Commands]; the only source of new ops. */
sealed interface Command {
    data class MarkSong(val song: String, val meta: SongMeta) : Command
    data class UnmarkSong(val song: String) : Command
    data class CreateStaticPlaylist(val name: String) : Command
    data class CreateDynamicPlaylist(val name: String, val expr: Expr) : Command
    data class SetExpression(val playlist: String, val expr: Expr) : Command
    data class RenamePlaylist(val playlist: String, val name: String) : Command
    data class RenameSong(val song: String, val title: String) : Command
    data class DeletePlaylist(val playlist: String) : Command

    /** Turns a dynamic playlist into a normal one holding its songs right now. */
    data class MaterializePlaylist(val playlist: String) : Command

    /** [meta] is needed only when the song was never marked before. */
    data class SongToAdd(val song: String, val meta: SongMeta? = null)
    data class AddSongs(val playlist: String, val songs: List<SongToAdd>) : Command
    data class RemoveSong(val playlist: String, val song: String) : Command

    /** [toIndex] is the index in the playlist after the song is taken out of it. */
    data class MoveSong(val playlist: String, val song: String, val toIndex: Int) : Command
}

/** Error codes are part of the spec (SEMANTICS §6) and shared with the Python core. */
data class CommandError(val code: String, val detail: Map<String, JsonElement> = emptyMap()) {
    fun toJson(): JsonObject = JsonObject(
        buildMap {
            put("error", JsonPrimitive(code))
            if (detail.isNotEmpty()) put("detail", JsonObject(detail))
        },
    )
}

sealed interface CommandResult {
    data class Ok(val ops: List<Op>) : CommandResult
    data class Failed(val error: CommandError) : CommandResult
}

class Commands(private val clock: HlcClock, private val rng: RandomSource) {
    private class Failure(val error: CommandError) : Exception(error.code)

    private fun fail(code: String, vararg detail: Pair<String, Any>): Nothing =
        throw Failure(CommandError(code, detail.associate { (k, v) -> k to toJson(v) }))

    private fun toJson(v: Any): JsonElement = when (v) {
        is String -> JsonPrimitive(v)
        is List<*> -> JsonArray(v.map { JsonPrimitive(it as String) })
        else -> error("unsupported detail value: $v")
    }

    fun execute(view: LibraryView, cmd: Command): CommandResult = try {
        CommandResult.Ok(run(view, cmd))
    } catch (f: Failure) {
        CommandResult.Failed(f.error)
    }

    private fun run(view: LibraryView, cmd: Command): List<Op> = when (cmd) {
        is Command.MarkSong -> {
            if (view.isMarked(cmd.song)) fail("already_marked", "song" to cmd.song)
            listOf(Op.SongMark(clock.now(), cmd.song, cmd.meta))
        }
        is Command.UnmarkSong -> {
            if (!view.isMarked(cmd.song)) fail("not_marked", "song" to cmd.song)
            listOf(Op.SongUnmark(clock.now(), cmd.song))
        }
        is Command.CreateStaticPlaylist -> {
            val name = cleanName(cmd.name)
            listOf(Op.PlaylistCreate(clock.now(), Ids.newPlaylistId(rng), PlaylistKind.STATIC, name))
        }
        is Command.CreateDynamicPlaylist -> {
            val name = cleanName(cmd.name)
            validateExpression(view, cmd.expr, null)
            listOf(Op.PlaylistCreate(clock.now(), Ids.newPlaylistId(rng), PlaylistKind.DYNAMIC, name, cmd.expr))
        }
        is Command.SetExpression -> {
            require(view, cmd.playlist, PlaylistKind.DYNAMIC)
            validateExpression(view, cmd.expr, cmd.playlist)
            listOf(Op.PlaylistSetExpression(clock.now(), cmd.playlist, cmd.expr))
        }
        is Command.RenamePlaylist -> {
            require(view, cmd.playlist, null)
            listOf(Op.PlaylistRename(clock.now(), cmd.playlist, cleanName(cmd.name)))
        }
        is Command.RenameSong -> {
            if (view.songs[cmd.song]?.meta == null) fail("unknown_song", "song" to cmd.song)
            listOf(Op.SongRename(clock.now(), cmd.song, cleanName(cmd.title)))
        }
        is Command.DeletePlaylist -> {
            require(view, cmd.playlist, null)
            val users = view.referrers(cmd.playlist)
            if (users.isNotEmpty()) fail("in_use", "playlists" to users)
            listOf(Op.PlaylistDelete(clock.now(), cmd.playlist))
        }
        is Command.MaterializePlaylist -> materialize(view, cmd)
        is Command.AddSongs -> addSongs(view, cmd)
        is Command.RemoveSong -> {
            val info = require(view, cmd.playlist, PlaylistKind.STATIC)
            if (info.members.none { it.first == cmd.song }) {
                fail("not_member", "playlist" to cmd.playlist, "song" to cmd.song)
            }
            listOf(Op.PlaylistRemoveSong(clock.now(), cmd.playlist, cmd.song))
        }
        is Command.MoveSong -> moveSong(view, cmd)
    }

    private fun materialize(view: LibraryView, cmd: Command.MaterializePlaylist): List<Op> {
        val info = require(view, cmd.playlist, PlaylistKind.DYNAMIC)
        val users = view.referrers(cmd.playlist)
        if (users.isNotEmpty()) fail("in_use", "playlists" to users)
        val newId = Ids.newPlaylistId(rng)
        val ops = ArrayList<Op>()
        ops.add(Op.PlaylistCreate(clock.now(), newId, PlaylistKind.STATIC, info.name))
        var last: String? = null
        for (song in view.evaluate(cmd.playlist).songs) {
            last = Positions.keyBetween(last, null)
            ops.add(Op.PlaylistAddSong(clock.now(), newId, song, last))
        }
        ops.add(Op.PlaylistDelete(clock.now(), cmd.playlist))
        return ops
    }

    private fun addSongs(view: LibraryView, cmd: Command.AddSongs): List<Op> {
        val info = require(view, cmd.playlist, PlaylistKind.STATIC)
        val present = info.members.mapTo(HashSet()) { it.first }
        var last = info.members.lastOrNull()?.second
        val ops = ArrayList<Op>()
        for (item in cmd.songs) {
            if (!present.add(item.song)) continue
            if (!view.isMarked(item.song)) {
                val meta = item.meta ?: view.songs[item.song]?.meta ?: fail("unknown_song", "song" to item.song)
                ops.add(Op.SongMark(clock.now(), item.song, meta))
            }
            last = Positions.keyBetween(last, null)
            ops.add(Op.PlaylistAddSong(clock.now(), cmd.playlist, item.song, last))
        }
        return ops
    }

    private fun moveSong(view: LibraryView, cmd: Command.MoveSong): List<Op> {
        val info = require(view, cmd.playlist, PlaylistKind.STATIC)
        val current = info.members.indexOfFirst { it.first == cmd.song }
        if (current < 0) fail("not_member", "playlist" to cmd.playlist, "song" to cmd.song)
        val others = info.members.filter { it.first != cmd.song }
        val index = cmd.toIndex.coerceIn(0, others.size)
        if (index == current) return emptyList()
        val a = if (index > 0) others[index - 1].second else null
        var b = if (index < others.size) others[index].second else null
        if (a != null && b != null && a >= b) {
            // Equal keys (concurrent inserts): use the next strictly greater key.
            b = others.drop(index).firstOrNull { it.second > a }?.second
        }
        return listOf(Op.PlaylistMoveSong(clock.now(), cmd.playlist, cmd.song, Positions.keyBetween(a, b)))
    }

    private fun cleanName(name: String): String = name.trim().ifEmpty { fail("blank_name") }

    private fun require(view: LibraryView, id: String, kind: PlaylistKind?): LibraryView.PlaylistInfo {
        val info = view.playlists[id] ?: fail("not_found", "playlist" to id)
        if (kind != null && info.kind != kind) fail("not_${kind.json}", "playlist" to id)
        return info
    }

    private fun validateExpression(view: LibraryView, expr: Expr, selfId: String?) {
        fun walk(e: Expr) {
            when (e) {
                is Expr.Ref -> when {
                    e.id == Ids.ALL -> Unit
                    e.id == selfId -> fail("invalid_expression", "reason" to "self_ref", "ref" to e.id)
                    e.id !in view.playlists -> fail("invalid_expression", "reason" to "unknown_ref", "ref" to e.id)
                }
                is Expr.SetOp -> {
                    if (e.op !in SetOperators.ALL) fail("invalid_expression", "reason" to "unknown_operator", "op" to e.op)
                    if (e.args.size < 2) fail("invalid_expression", "reason" to "too_few_args", "op" to e.op)
                    e.args.forEach(::walk)
                }
            }
        }
        walk(expr)
        if (selfId != null) {
            for (ref in expr.refs()) {
                if (ref != Ids.ALL && view.reaches(ref, selfId)) fail("invalid_expression", "reason" to "cycle", "ref" to ref)
            }
        }
    }

    companion object {
        /** The JSON form of commands (used by tests and by the PC HTTP API). */
        fun decode(e: JsonElement): Command {
            try {
                val o = e.jsonObject
                fun s(key: String) = o.getValue(key).jsonPrimitive.content
                return when (s("type")) {
                    "markSong" -> Command.MarkSong(s("song"), Codec.decodeMeta(o["meta"]))
                    "unmarkSong" -> Command.UnmarkSong(s("song"))
                    "createStaticPlaylist" -> Command.CreateStaticPlaylist(s("name"))
                    "createDynamicPlaylist" -> Command.CreateDynamicPlaylist(s("name"), Codec.decodeExpr(o["expr"]))
                    "setExpression" -> Command.SetExpression(s("playlist"), Codec.decodeExpr(o["expr"]))
                    "renamePlaylist" -> Command.RenamePlaylist(s("playlist"), s("name"))
                    "deletePlaylist" -> Command.DeletePlaylist(s("playlist"))
                    "materializePlaylist" -> Command.MaterializePlaylist(s("playlist"))
                    "addSongs" -> Command.AddSongs(
                        s("playlist"),
                        o.getValue("songs").jsonArray.map {
                            val item = it.jsonObject
                            Command.SongToAdd(
                                item.getValue("song").jsonPrimitive.content,
                                item["meta"]?.let(Codec::decodeMeta),
                            )
                        },
                    )
                    "removeSong" -> Command.RemoveSong(s("playlist"), s("song"))
                    "moveSong" -> Command.MoveSong(s("playlist"), s("song"), o.getValue("toIndex").jsonPrimitive.int)
                    else -> throw FormatException("unknown command type: ${s("type")}")
                }
            } catch (ex: NoSuchElementException) {
                throw FormatException("malformed command: ${ex.message}")
            } catch (ex: IllegalArgumentException) {
                throw FormatException("malformed command: ${ex.message}")
            }
        }
    }
}
