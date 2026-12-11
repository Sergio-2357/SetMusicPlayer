package app.setmusicplayer.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

open class FormatException(message: String) : Exception(message)

/** The data was written by a newer app version (SYNC §7). */
class UnsupportedFormatException(message: String) : FormatException(message)

/** Canonical JSON: sorted keys (by code point), no whitespace, non-ASCII kept as-is. Same bytes as the Python core. */
object Canonical {
    fun encode(e: JsonElement): String = StringBuilder().also { it.write(e) }.toString()

    /** String order by Unicode code point (= UTF-8 byte order), unlike [String.compareTo]. */
    fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a.codePointAt(i)
            val cb = b.codePointAt(j)
            if (ca != cb) return ca.compareTo(cb)
            i += Character.charCount(ca)
            j += Character.charCount(cb)
        }
        return (a.length - i).compareTo(b.length - j)
    }

    private fun StringBuilder.write(e: JsonElement) {
        when (e) {
            is JsonNull -> append("null")
            is JsonPrimitive -> if (e.isString) writeString(e.content) else append(e.content)
            is JsonArray -> {
                append('[')
                e.forEachIndexed { i, item ->
                    if (i > 0) append(',')
                    write(item)
                }
                append(']')
            }
            is JsonObject -> {
                append('{')
                e.keys.sortedWith(::compare).forEachIndexed { i, key ->
                    if (i > 0) append(',')
                    writeString(key)
                    append(':')
                    write(e.getValue(key))
                }
                append('}')
            }
        }
    }

    private fun StringBuilder.writeString(s: String) {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                else -> if (ch < ' ') {
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }
}

/** JSON ↔ model (FORMAT §3–6). Decoders validate and throw [FormatException]. */
object Codec {
    // --- helpers ----------------------------------------------------------------------------

    private fun obj(e: JsonElement?, what: String): JsonObject =
        e as? JsonObject ?: throw FormatException("$what: expected object")

    private fun str(e: JsonElement?, what: String): String {
        val p = e as? JsonPrimitive
        if (p == null || p is JsonNull || !p.isString) throw FormatException("$what: expected string")
        return p.content
    }

    private fun long(e: JsonElement?, what: String): Long {
        val p = e as? JsonPrimitive
        if (p == null || p is JsonNull || p.isString) throw FormatException("$what: expected integer")
        return p.content.toLongOrNull() ?: throw FormatException("$what: expected integer")
    }

    private fun bool(e: JsonElement?, what: String): Boolean {
        val p = e as? JsonPrimitive
        if (p == null || p is JsonNull || p.isString) throw FormatException("$what: expected boolean")
        return when (p.content) {
            "true" -> true
            "false" -> false
            else -> throw FormatException("$what: expected boolean")
        }
    }

    private fun hlc(e: JsonElement?, what: String): String {
        val s = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
        if (s == null || !Hlc.isValid(s)) throw FormatException("$what: invalid clock")
        return s
    }

    private fun kind(e: JsonElement?): PlaylistKind {
        val s = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
        return s?.let { PlaylistKind.fromJson(it) } ?: throw FormatException("unknown playlist kind: $e")
    }

    fun checkFormat(o: JsonObject) {
        val version = long(o["format"], "format")
        if (version > FORMAT_VERSION) throw UnsupportedFormatException("format $version > $FORMAT_VERSION")
    }

    private fun <T> encReg(r: Register<T>, enc: (T) -> JsonElement): JsonElement =
        JsonObject(mapOf("v" to enc(r.v), "c" to JsonPrimitive(r.c)))

    private fun <T> decReg(e: JsonElement?, what: String, dec: (JsonElement?) -> T): Register<T> {
        val o = obj(e, what)
        return Register(dec(o["v"]), hlc(o["c"], "$what.c"))
    }

    // --- song meta ----------------------------------------------------------------------------

    private val META_KEYS = setOf("title", "artist", "durationMs", "ext", "originalName")

    fun encodeMeta(m: SongMeta): JsonObject = JsonObject(
        LinkedHashMap<String, JsonElement>(m.extra).apply {
            put("title", JsonPrimitive(m.title))
            put("artist", JsonPrimitive(m.artist))
            put("durationMs", JsonPrimitive(m.durationMs))
            put("ext", JsonPrimitive(m.ext))
            put("originalName", JsonPrimitive(m.originalName))
        },
    )

    fun decodeMeta(e: JsonElement?): SongMeta {
        val o = obj(e, "meta")
        return SongMeta(
            title = str(o["title"], "title"),
            artist = str(o["artist"], "artist"),
            durationMs = long(o["durationMs"], "durationMs"),
            ext = str(o["ext"], "ext"),
            originalName = str(o["originalName"], "originalName"),
            extra = JsonObject(o.filterKeys { it !in META_KEYS }),
        )
    }

    // --- expressions ---------------------------------------------------------------------------

    fun encodeExpr(e: Expr?): JsonElement = when (e) {
        null -> JsonNull
        is Expr.Ref -> JsonObject(mapOf("ref" to JsonPrimitive(e.id)))
        is Expr.SetOp -> JsonObject(mapOf("op" to JsonPrimitive(e.op), "args" to JsonArray(e.args.map(::encodeExpr))))
    }

    fun decodeExpr(e: JsonElement?): Expr {
        val o = obj(e, "expr")
        if ("ref" in o) return Expr.Ref(str(o["ref"], "ref"))
        val args = o["args"] as? JsonArray ?: throw FormatException("expr.args: expected array")
        return Expr.SetOp(str(o["op"], "op"), args.map(::decodeExpr))
    }

    private fun decodeExprOrNull(e: JsonElement?): Expr? = if (e == null || e is JsonNull) null else decodeExpr(e)

    // --- state -----------------------------------------------------------------------------------

    fun encodeState(state: LibraryState): Map<String, JsonElement> {
        val songs = LinkedHashMap<String, JsonElement>()
        for ((id, rec) in state.songs) {
            val s = LinkedHashMap<String, JsonElement>()
            rec.meta?.let { s["meta"] = encReg(it, ::encodeMeta) }
            rec.marked?.let { s["marked"] = encReg(it) { v -> JsonPrimitive(v) } }
            rec.unmarkedAt?.let { s["unmarkedAt"] = JsonPrimitive(it) }
            rec.title?.let { s["title"] = encReg(it) { v -> JsonPrimitive(v) } }
            songs[id] = JsonObject(s)
        }
        val playlists = LinkedHashMap<String, JsonElement>()
        for ((id, rec) in state.playlists) {
            val p = LinkedHashMap<String, JsonElement>()
            rec.kind?.let { p["kind"] = JsonPrimitive(it.json) }
            rec.createdAt?.let { p["createdAt"] = JsonPrimitive(it) }
            rec.name?.let { p["name"] = encReg(it) { v -> JsonPrimitive(v) } }
            rec.deleted?.let { p["deleted"] = encReg(it) { v -> JsonPrimitive(v) } }
            rec.expr?.let { p["expr"] = encReg(it, ::encodeExpr) }
            if (rec.members.isNotEmpty()) {
                p["members"] = JsonObject(
                    rec.members.mapValues { (_, m) ->
                        val mj = LinkedHashMap<String, JsonElement>()
                        m.inReg?.let { mj["in"] = encReg(it) { v -> JsonPrimitive(v) } }
                        m.pos?.let { mj["pos"] = encReg(it) { v -> JsonPrimitive(v) } }
                        JsonObject(mj)
                    },
                )
            }
            playlists[id] = JsonObject(p)
        }
        return linkedMapOf("songs" to JsonObject(songs), "playlists" to JsonObject(playlists))
    }

    fun decodeState(e: JsonElement): LibraryState {
        val o = obj(e, "state")
        val state = LibraryState()
        for ((id, sv) in obj(o["songs"] ?: JsonObject(emptyMap()), "songs")) {
            val sj = obj(sv, "song")
            state.songs[id] = SongRecord(
                meta = sj["meta"]?.let { decReg(it, "meta", ::decodeMeta) },
                marked = sj["marked"]?.let { decReg(it, "marked") { v -> bool(v, "marked") } },
                unmarkedAt = sj["unmarkedAt"]?.takeIf { it !is JsonNull }?.let { hlc(it, "unmarkedAt") },
                title = sj["title"]?.let { decReg(it, "title") { v -> str(v, "title") } },
            )
        }
        for ((id, pv) in obj(o["playlists"] ?: JsonObject(emptyMap()), "playlists")) {
            val pj = obj(pv, "playlist")
            val rec = PlaylistRecord(
                kind = pj["kind"]?.let(::kind),
                createdAt = pj["createdAt"]?.let { hlc(it, "createdAt") },
                name = pj["name"]?.let { decReg(it, "name") { v -> str(v, "name") } },
                deleted = pj["deleted"]?.let { decReg(it, "deleted") { v -> bool(v, "deleted") } },
                expr = pj["expr"]?.let { decReg(it, "expr", ::decodeExprOrNull) },
            )
            for ((songId, mv) in obj(pj["members"] ?: JsonObject(emptyMap()), "members")) {
                val mj = obj(mv, "member")
                rec.members[songId] = Member(
                    inReg = mj["in"]?.let { decReg(it, "in") { v -> bool(v, "in") } },
                    pos = mj["pos"]?.let { decReg(it, "pos") { v -> str(v, "pos") } },
                )
            }
            state.playlists[id] = rec
        }
        return state
    }

    // --- ops -------------------------------------------------------------------------------------

    fun encodeOp(op: Op): JsonObject {
        val m = linkedMapOf<String, JsonElement>("t" to JsonPrimitive(op.type), "c" to JsonPrimitive(op.c))
        when (op) {
            is Op.SongMark -> {
                m["song"] = JsonPrimitive(op.song)
                m["meta"] = encodeMeta(op.meta)
            }
            is Op.SongUnmark -> m["song"] = JsonPrimitive(op.song)
            is Op.SongRename -> {
                m["song"] = JsonPrimitive(op.song)
                m["title"] = JsonPrimitive(op.title)
            }
            is Op.PlaylistCreate -> {
                m["pl"] = JsonPrimitive(op.pl)
                m["kind"] = JsonPrimitive(op.kind.json)
                m["name"] = JsonPrimitive(op.name)
                op.expr?.let { m["expr"] = encodeExpr(it) }
            }
            is Op.PlaylistRename -> {
                m["pl"] = JsonPrimitive(op.pl)
                m["name"] = JsonPrimitive(op.name)
            }
            is Op.PlaylistDelete -> m["pl"] = JsonPrimitive(op.pl)
            is Op.PlaylistSetExpression -> {
                m["pl"] = JsonPrimitive(op.pl)
                m["expr"] = encodeExpr(op.expr)
            }
            is Op.PlaylistAddSong -> {
                m["pl"] = JsonPrimitive(op.pl)
                m["song"] = JsonPrimitive(op.song)
                m["pos"] = JsonPrimitive(op.pos)
            }
            is Op.PlaylistRemoveSong -> {
                m["pl"] = JsonPrimitive(op.pl)
                m["song"] = JsonPrimitive(op.song)
            }
            is Op.PlaylistMoveSong -> {
                m["pl"] = JsonPrimitive(op.pl)
                m["song"] = JsonPrimitive(op.song)
                m["pos"] = JsonPrimitive(op.pos)
            }
        }
        return JsonObject(m)
    }

    fun decodeOp(e: JsonElement): Op {
        val o = obj(e, "op")
        val t = (o["t"] as? JsonPrimitive)?.content
        val c = hlc(o["c"], "op.c")
        return when (t) {
            "song.mark" -> Op.SongMark(c, str(o["song"], "song"), decodeMeta(o["meta"]))
            "song.unmark" -> Op.SongUnmark(c, str(o["song"], "song"))
            "song.rename" -> Op.SongRename(c, str(o["song"], "song"), str(o["title"], "title"))
            "playlist.create" -> {
                val kind = kind(o["kind"])
                val expr = decodeExprOrNull(o["expr"])
                if (kind == PlaylistKind.DYNAMIC && expr == null) throw FormatException("dynamic playlist.create needs expr")
                Op.PlaylistCreate(c, str(o["pl"], "pl"), kind, str(o["name"], "name"), expr)
            }
            "playlist.rename" -> Op.PlaylistRename(c, str(o["pl"], "pl"), str(o["name"], "name"))
            "playlist.delete" -> Op.PlaylistDelete(c, str(o["pl"], "pl"))
            "playlist.setExpression" -> Op.PlaylistSetExpression(c, str(o["pl"], "pl"), decodeExpr(o["expr"]))
            "playlist.addSong" -> Op.PlaylistAddSong(c, str(o["pl"], "pl"), str(o["song"], "song"), str(o["pos"], "pos"))
            "playlist.removeSong" -> Op.PlaylistRemoveSong(c, str(o["pl"], "pl"), str(o["song"], "song"))
            "playlist.moveSong" -> Op.PlaylistMoveSong(c, str(o["pl"], "pl"), str(o["song"], "song"), str(o["pos"], "pos"))
            else -> throw UnsupportedFormatException("unknown op type: $t")
        }
    }

    // --- files --------------------------------------------------------------------------------------

    data class Batch(val device: String, val seq: Long, val ops: List<Op>)

    data class Snapshot(val device: String, val covers: Map<String, Long>, val state: LibraryState)

    fun encodeBatch(batch: Batch): JsonObject = JsonObject(
        linkedMapOf(
            "format" to JsonPrimitive(FORMAT_VERSION),
            "device" to JsonPrimitive(batch.device),
            "seq" to JsonPrimitive(batch.seq),
            "ops" to JsonArray(batch.ops.map(::encodeOp)),
        ),
    )

    fun decodeBatch(e: JsonElement): Batch {
        val o = obj(e, "batch")
        checkFormat(o)
        val ops = o["ops"] as? JsonArray ?: throw FormatException("ops: expected array")
        return Batch(str(o["device"], "device"), long(o["seq"], "seq"), ops.map(::decodeOp))
    }

    fun encodeSnapshot(snapshot: Snapshot): JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "format" to JsonPrimitive(FORMAT_VERSION),
            "device" to JsonPrimitive(snapshot.device),
            "covers" to JsonObject(snapshot.covers.mapValues { JsonPrimitive(it.value) }),
        ) + encodeState(snapshot.state),
    )

    fun decodeSnapshot(e: JsonElement): Snapshot {
        val o = obj(e, "snapshot")
        checkFormat(o)
        val covers = obj(o["covers"], "covers").mapValues { (_, v) -> long(v, "covers") }
        return Snapshot(str(o["device"], "device"), covers, decodeState(o))
    }

    fun encodeStateFile(state: LibraryState): JsonObject =
        JsonObject(linkedMapOf<String, JsonElement>("format" to JsonPrimitive(FORMAT_VERSION)) + encodeState(state))

    fun decodeStateFile(e: JsonElement): LibraryState {
        val o = obj(e, "state file")
        checkFormat(o)
        return decodeState(o)
    }
}
