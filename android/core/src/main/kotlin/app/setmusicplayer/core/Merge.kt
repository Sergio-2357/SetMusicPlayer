package app.setmusicplayer.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Applying ops and merging states (SEMANTICS §2). Every function is commutative,
 * associative and idempotent: order and repetition never change the result.
 */
object Merge {
    /**
     * Last writer wins. Equal clocks with different values (never produced by a
     * correct app) are resolved by comparing canonical JSON, to stay deterministic.
     */
    fun <T> reg(a: Register<T>?, b: Register<T>?, enc: (T) -> JsonElement): Register<T>? {
        if (a == null) return b
        if (b == null) return a
        if (a.c != b.c) return if (a.c > b.c) a else b
        if (a.v == b.v) return a
        return if (Canonical.compare(Canonical.encode(enc(a.v)), Canonical.encode(enc(b.v))) >= 0) a else b
    }

    private fun bool(a: Register<Boolean>?, b: Register<Boolean>?) = reg(a, b) { JsonPrimitive(it) }

    private fun string(a: Register<String>?, b: Register<String>?) = reg(a, b) { JsonPrimitive(it) }

    private fun maxClock(a: String?, b: String?): String? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }

    /** kind/createdAt never change; if two disagree (corrupt data) the earliest wins. */
    private fun mergeKind(rec: PlaylistRecord, kind: PlaylistKind?, createdAt: String?) {
        if (kind == null || createdAt == null) return
        val current = rec.createdAt
        if (current == null || createdAt < current || (createdAt == current && kind.json < (rec.kind?.json ?: ""))) {
            rec.kind = kind
            rec.createdAt = createdAt
        }
    }

    private fun LibraryState.song(id: String) = songs.getOrPut(id) { SongRecord() }

    private fun LibraryState.playlist(id: String) = playlists.getOrPut(id) { PlaylistRecord() }

    private fun LibraryState.member(pl: String, song: String) = playlist(pl).members.getOrPut(song) { Member() }

    fun apply(state: LibraryState, op: Op) {
        when (op) {
            is Op.SongMark -> state.song(op.song).apply {
                meta = reg(meta, Register(op.meta, op.c), Codec::encodeMeta)
                marked = bool(marked, Register(true, op.c))
            }
            is Op.SongUnmark -> state.song(op.song).apply {
                marked = bool(marked, Register(false, op.c))
                unmarkedAt = maxClock(unmarkedAt, op.c)
            }
            is Op.SongRename -> state.song(op.song).apply { title = string(title, Register(op.title, op.c)) }
            is Op.PlaylistCreate -> state.playlist(op.pl).apply {
                mergeKind(this, op.kind, op.c)
                name = string(name, Register(op.name, op.c))
                deleted = bool(deleted, Register(false, op.c))
                if (op.kind == PlaylistKind.DYNAMIC) expr = reg(expr, Register(op.expr, op.c), Codec::encodeExpr)
            }
            is Op.PlaylistRename -> state.playlist(op.pl).apply { name = string(name, Register(op.name, op.c)) }
            is Op.PlaylistDelete -> state.playlist(op.pl).apply { deleted = bool(deleted, Register(true, op.c)) }
            is Op.PlaylistSetExpression -> state.playlist(op.pl).apply {
                expr = reg(expr, Register(op.expr, op.c), Codec::encodeExpr)
            }
            is Op.PlaylistAddSong -> state.member(op.pl, op.song).apply {
                inReg = bool(inReg, Register(true, op.c))
                pos = string(pos, Register(op.pos, op.c))
            }
            is Op.PlaylistRemoveSong -> state.member(op.pl, op.song).apply { inReg = bool(inReg, Register(false, op.c)) }
            is Op.PlaylistMoveSong -> state.member(op.pl, op.song).apply { pos = string(pos, Register(op.pos, op.c)) }
        }
    }

    fun applyAll(state: LibraryState, ops: Iterable<Op>) = ops.forEach { apply(state, it) }

    /** Merge [other] into [into]. [other] is not modified and shares no mutable objects afterwards. */
    fun state(into: LibraryState, other: LibraryState) {
        for ((id, src) in other.songs) {
            into.song(id).apply {
                meta = reg(meta, src.meta, Codec::encodeMeta)
                marked = bool(marked, src.marked)
                unmarkedAt = maxClock(unmarkedAt, src.unmarkedAt)
                title = string(title, src.title)
            }
        }
        for ((id, src) in other.playlists) {
            val dst = into.playlist(id)
            mergeKind(dst, src.kind, src.createdAt)
            dst.name = string(dst.name, src.name)
            dst.deleted = bool(dst.deleted, src.deleted)
            dst.expr = reg(dst.expr, src.expr, Codec::encodeExpr)
            for ((songId, m) in src.members) {
                dst.members.getOrPut(songId) { Member() }.apply {
                    inReg = bool(inReg, m.inReg)
                    pos = string(pos, m.pos)
                }
            }
        }
    }

    fun copy(state: LibraryState): LibraryState = LibraryState().also { state(it, state) }
}
