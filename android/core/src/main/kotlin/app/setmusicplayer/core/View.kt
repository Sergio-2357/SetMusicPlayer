package app.setmusicplayer.core

/**
 * The effective library (SEMANTICS §3–4). Computed eagerly from a state and
 * immutable afterwards, so it can be shared across threads (UI, playback)
 * while the state keeps evolving.
 */
class LibraryView(state: LibraryState) {
    data class SongInfo(
        val id: String,
        val meta: SongMeta?,
        val marked: Boolean,
        /** Clock of the last mark/unmark. */
        val markedAt: String?,
    )

    data class PlaylistInfo(
        val id: String,
        val name: String,
        val kind: PlaylistKind,
        /** Dynamic playlists only. */
        val expr: Expr?,
        /** Static playlists only: counted (songId, pos) pairs in playlist order. */
        val members: List<Pair<String, String>>,
        /** Clock of its creation (names the device that created it). */
        val createdAt: String? = null,
    )

    data class Evaluation(val songs: List<String>, val broken: Boolean)

    val songs: Map<String, SongInfo>

    /** Marked songs, newest marked first. */
    val allSongs: List<String>

    /** Visible playlists. */
    val playlists: Map<String, PlaylistInfo>

    /** Visible playlist ids sorted by normalized name, then id. */
    val playlistOrder: List<String>

    private val cyclic: Set<String>
    private val evaluations = HashMap<String, Evaluation>()

    init {
        songs = state.songs.mapValues { (id, rec) ->
            val title = rec.title?.v
            SongInfo(id, rec.meta?.v?.let { if (title != null) it.copy(title = title) else it }, rec.marked?.v == true, rec.marked?.c)
        }
        allSongs = songs.values.filter { it.marked }
            .sortedWith(compareByDescending<SongInfo> { it.markedAt ?: "" }.thenBy { it.id })
            .map { it.id }

        val visible = LinkedHashMap<String, PlaylistInfo>()
        for ((id, rec) in state.playlists) {
            val kind = rec.kind ?: continue
            val name = rec.name ?: continue
            val deleted = rec.deleted ?: continue
            if (deleted.v) continue
            val members = if (kind == PlaylistKind.STATIC) {
                rec.members.mapNotNull { (songId, m) ->
                    val inReg = m.inReg ?: return@mapNotNull null
                    if (!inReg.v) return@mapNotNull null
                    val song = state.songs[songId] ?: return@mapNotNull null
                    if (song.marked?.v != true) return@mapNotNull null
                    val unmarkedAt = song.unmarkedAt
                    if (unmarkedAt != null && inReg.c <= unmarkedAt) return@mapNotNull null
                    songId to (m.pos?.v ?: "")
                }.sortedWith(compareBy<Pair<String, String>> { it.second }.thenBy { it.first })
            } else {
                emptyList()
            }
            val expr = if (kind == PlaylistKind.DYNAMIC) rec.expr?.v else null
            visible[id] = PlaylistInfo(id, name.v, kind, expr, members, rec.createdAt)
        }
        playlists = visible
        playlistOrder = visible.keys.sortedWith(
            compareBy<String, String>(Canonical::compare) { Search.normalize(visible.getValue(it).name) }
                .thenBy { it },
        )
        cyclic = findCyclic()
        for (id in playlistOrder) evaluateRef(id)
    }

    // --- queries ------------------------------------------------------------------------------

    fun isMarked(songId: String): Boolean = songs[songId]?.marked == true

    /** Ordered songs of [Ids.ALL] or a playlist id. Unknown/deleted ids give an empty broken result. */
    fun evaluate(ref: String): Evaluation =
        if (ref == Ids.ALL) Evaluation(allSongs, false) else evaluations[ref] ?: EMPTY_BROKEN

    fun memberIds(playlistId: String): List<String> = playlists[playlistId]?.members?.map { it.first } ?: emptyList()

    /** Visible dynamic playlists (other than [playlistId]) whose expression refers to it directly. */
    fun referrers(playlistId: String): List<String> = playlistOrder.filter { p ->
        p != playlistId && playlists.getValue(p).expr?.refs()?.contains(playlistId) == true
    }

    /** True if [target] is reachable from [start] through expressions. */
    fun reaches(start: String, target: String): Boolean {
        val seen = HashSet<String>()
        val stack = ArrayDeque(listOf(start))
        while (stack.isNotEmpty()) {
            val p = stack.removeLast()
            if (p == target) return true
            if (!seen.add(p)) continue
            playlists[p]?.expr?.let { stack.addAll(it.refs()) }
        }
        return false
    }

    // --- evaluation -------------------------------------------------------------------------------

    private fun dynamicEdges(id: String): List<String> =
        playlists[id]?.expr?.refs()?.filter { playlists[it]?.kind == PlaylistKind.DYNAMIC } ?: emptyList()

    /** Dynamic playlists that can reach themselves. */
    private fun findCyclic(): Set<String> {
        val result = HashSet<String>()
        for ((id, info) in playlists) {
            if (info.kind != PlaylistKind.DYNAMIC) continue
            val seen = HashSet<String>()
            val stack = ArrayDeque(dynamicEdges(id))
            while (stack.isNotEmpty()) {
                val p = stack.removeLast()
                if (p == id) {
                    result.add(id)
                    break
                }
                if (seen.add(p)) stack.addAll(dynamicEdges(p))
            }
        }
        return result
    }

    /** Evaluates an expression that is not saved as a playlist (playing a combination, SEMANTICS §4). */
    fun evaluateExpression(expr: Expr): Evaluation = evaluateExpr(expr)

    private fun evaluateRef(ref: String): Evaluation {
        if (ref == Ids.ALL) return Evaluation(allSongs, false)
        evaluations[ref]?.let { return it }
        val info = playlists[ref] ?: return EMPTY_BROKEN
        val result = when {
            info.kind == PlaylistKind.STATIC -> Evaluation(info.members.map { it.first }, false)
            ref in cyclic || info.expr == null -> EMPTY_BROKEN
            else -> evaluateExpr(info.expr)
        }
        evaluations[ref] = result
        return result
    }

    private fun evaluateExpr(expr: Expr): Evaluation {
        if (expr is Expr.Ref) return evaluateRef(expr.id)
        val op = expr as Expr.SetOp
        if (op.args.isEmpty()) return EMPTY_BROKEN
        val args = op.args.map(::evaluateExpr)
        val broken = args.any { it.broken }
        val first = args[0].songs
        return when (op.op) {
            SetOperators.UNION -> {
                val seen = LinkedHashSet<String>()
                args.forEach { seen.addAll(it.songs) }
                Evaluation(seen.toList(), broken)
            }
            SetOperators.INTERSECTION -> {
                val others = args.drop(1).map { it.songs.toHashSet() }
                Evaluation(first.filter { s -> others.all { s in it } }, broken)
            }
            SetOperators.DIFFERENCE -> {
                val removed = args.drop(1).flatMapTo(HashSet()) { it.songs }
                Evaluation(first.filter { it !in removed }, broken)
            }
            SetOperators.SYMMETRIC_DIFFERENCE -> {
                var acc = first
                for (b in args.drop(1)) {
                    val accSet = acc.toHashSet()
                    val bSet = b.songs.toHashSet()
                    acc = acc.filter { it !in bSet } + b.songs.filter { it !in accSet }
                }
                Evaluation(acc, broken)
            }
            else -> EMPTY_BROKEN
        }
    }

    private companion object {
        val EMPTY_BROKEN = Evaluation(emptyList(), true)
    }
}
