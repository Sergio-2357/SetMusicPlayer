package app.setmusicplayer.library

import app.setmusicplayer.core.Candidates
import app.setmusicplayer.core.LibraryView
import app.setmusicplayer.core.PlaylistKind
import app.setmusicplayer.core.Search
import app.setmusicplayer.core.SongMeta

/** A song or candidate as screens show it. */
data class SongItem(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    /** True for unmarked candidates (the New list). */
    val isNew: Boolean,
    /** Normalized text for search (SEMANTICS §9). */
    val searchText: String,
)

data class PlaylistItem(
    val id: String,
    val name: String,
    val kind: PlaylistKind,
    val songCount: Int,
    val broken: Boolean,
    val searchText: String,
)

/**
 * Everything the screens list, derived from one library view and one file-index
 * snapshot. Immutable; rebuilt off the main thread whenever either changes.
 */
class Catalog(val view: LibraryView, files: List<FileEntry>) {
    /** Marked songs, newest first. */
    val allSongs: List<SongItem>

    /** Unmarked candidates, newest first, one per songId. */
    val newSongs: List<SongItem>

    /** Visible playlists in list order. */
    val playlists: List<PlaylistItem>

    private val songsById: Map<String, SongItem>
    private val candidateFiles: Map<String, FileEntry>

    init {
        allSongs = view.allSongs.mapNotNull { id ->
            val meta = view.songs[id]?.meta ?: return@mapNotNull null
            SongItem(id, meta.title, meta.artist, meta.durationMs, false, Search.songText(meta.title, meta.artist, meta.originalName))
        }
        val newest = LinkedHashMap<String, FileEntry>()
        for (f in files.sortedByDescending { it.addedAt }) {
            val id = f.songId ?: continue
            if (view.isMarked(id)) continue
            newest.putIfAbsent(id, f)
        }
        candidateFiles = newest
        newSongs = newest.map { (id, f) ->
            SongItem(id, f.title, f.artist, f.durationMs, true, Search.songText(f.title, f.artist, f.name))
        }
        songsById = (allSongs + newSongs).associateBy { it.id }
        playlists = view.playlistOrder.map { id ->
            val info = view.playlists.getValue(id)
            val evaluation = view.evaluate(id)
            PlaylistItem(id, info.name, info.kind, evaluation.songs.size, evaluation.broken, Search.normalize(info.name))
        }
    }

    fun song(id: String): SongItem? = songsById[id]

    fun playlist(id: String): PlaylistItem? = playlists.firstOrNull { it.id == id }

    fun playlistSongs(id: String): List<SongItem> = view.evaluate(id).songs.mapNotNull(songsById::get)

    /** Metadata to mark a candidate with (FORMAT §4). */
    fun candidateMeta(songId: String): SongMeta? = candidateFiles[songId]?.let { f ->
        SongMeta(
            title = f.title.ifBlank { Candidates.titleFromFileName(f.name) },
            artist = f.artist,
            durationMs = f.durationMs,
            ext = Candidates.extension(f.name),
            originalName = f.name,
        )
    }
}

fun List<SongItem>.search(query: String): List<SongItem> {
    val words = Search.queryWords(query)
    return if (words.isEmpty()) this else filter { Search.matches(words, it.searchText) }
}

fun List<PlaylistItem>.searchPlaylists(query: String): List<PlaylistItem> {
    val words = Search.queryWords(query)
    return if (words.isEmpty()) this else filter { Search.matches(words, it.searchText) }
}
