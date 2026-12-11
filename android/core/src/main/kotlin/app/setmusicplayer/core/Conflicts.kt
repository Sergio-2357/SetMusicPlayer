package app.setmusicplayer.core

/**
 * Name clashes between devices (SEMANTICS §12). When two devices each had a
 * playlist called "Gym", or each marked a different recording titled "Intro"
 * by the same artist, both are numbered ("Gym 1", "Gym 2"). Nothing is deleted
 * or merged. The result depends only on the library, so every device that sees
 * the clash proposes the same names and the renames converge.
 */
object Conflicts {
    fun resolve(view: LibraryView): List<Command> = playlists(view) + songs(view)

    private fun key(text: String) = text.trim().lowercase()

    private fun device(hlc: String?): String? = hlc?.let { runCatching { Hlc.parse(it).deviceId }.getOrNull() }

    private fun playlists(view: LibraryView): List<Command> {
        val all = view.playlists.values
        val taken = all.mapTo(HashSet()) { key(it.name) }
        val out = ArrayList<Command>()
        for ((_, group) in all.groupBy { key(it.name) }.toSortedMap()) {
            if (group.size < 2 || group.mapNotNull { device(it.createdAt) }.toSet().size < 2) continue
            var n = 1
            for (p in group.sortedWith(compareBy({ it.createdAt ?: "" }, { it.id }))) {
                val name = numbered(p.name.trim(), taken) { n++ }
                out += Command.RenamePlaylist(p.id, name)
            }
        }
        return out
    }

    private fun songs(view: LibraryView): List<Command> {
        val marked = view.allSongs.mapNotNull { id -> view.songs[id]?.takeIf { it.meta != null } }
        fun songKey(title: String, artist: String) = key(title) + "\u0000" + key(artist)
        val taken = marked.mapTo(HashSet()) { songKey(it.meta!!.title, it.meta.artist) }
        val out = ArrayList<Command>()
        for ((_, group) in marked.groupBy { songKey(it.meta!!.title, it.meta.artist) }.toSortedMap()) {
            if (group.size < 2 || group.mapNotNull { device(it.markedAt) }.toSet().size < 2) continue
            val artist = group.first().meta!!.artist
            var n = 1
            for (s in group.sortedWith(compareBy({ it.markedAt ?: "" }, { it.id }))) {
                var title: String
                do {
                    title = "${s.meta!!.title.trim()} ${n++}"
                } while (!taken.add(songKey(title, artist)))
                out += Command.RenameSong(s.id, title)
            }
        }
        return out
    }

    /** "[base] N" with the next N whose name is still free; records it as taken. */
    private inline fun numbered(base: String, taken: MutableSet<String>, next: () -> Int): String {
        var name: String
        do {
            name = "$base ${next()}"
        } while (!taken.add(key(name)))
        return name
    }
}
