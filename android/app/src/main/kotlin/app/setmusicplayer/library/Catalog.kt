package app.setmusicplayer.library

import app.setmusicplayer.core.Plays
import app.setmusicplayer.core.Candidates
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.LibraryView
import app.setmusicplayer.core.PlaylistKind
import app.setmusicplayer.core.Search
import app.setmusicplayer.core.SongMeta
import app.setmusicplayer.playback.Track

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
/**
 * What the screens show, from the library, the files on this phone and the
 * songs' play weights (SEMANTICS §15: songId → weight; none = never played).
 */
class Catalog(
    val view: LibraryView,
    files: List<FileEntry>,
    songWeights: Map<String, Double> = emptyMap(),
    sizeRoot: Double = Plays.DEFAULT_SIZE_ROOT,
) {
    /** Marked songs, newest first. */
    val allSongs: List<SongItem>

    /** Unmarked candidates, newest first, one per songId. */
    val newSongs: List<SongItem>

    /** Visible playlists, most listened first (SEMANTICS §15), then by name. */
    val playlists: List<PlaylistItem>

    private val songsById: Map<String, SongItem>
    private val candidateFiles: Map<String, FileEntry>

    /** songId → the file to play it from (the user's own copy first). */
    private val localFiles: Map<String, String>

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
        localFiles = files.filter { it.songId != null }
            .sortedBy { if (it.owner == FileOwner.USER) 0 else 1 }
            .distinctBy { it.songId }
            .associate { it.songId!! to it.key }
        newSongs = newest.map { (id, f) ->
            SongItem(id, f.title, f.artist, f.durationMs, true, Search.songText(f.title, f.artist, f.name))
        }
        songsById = (allSongs + newSongs).associateBy { it.id }
        playlists = Plays.rank(view.playlistOrder, { view.evaluate(it).songs }, songWeights, sizeRoot).map { id ->
            val info = view.playlists.getValue(id)
            val evaluation = view.evaluate(id)
            PlaylistItem(id, info.name, info.kind, evaluation.songs.size, evaluation.broken, Search.normalize(info.name))
        }
    }

    fun song(id: String): SongItem? = songsById[id]

    fun playlist(id: String): PlaylistItem? = playlists.firstOrNull { it.id == id }

    /** The local file of a song, or null if it isn't on this device (yet). */
    fun localUri(songId: String): String? = localFiles[songId]

    /** Songs of a playlist, or of All songs for [app.setmusicplayer.core.Ids.ALL]. */
    fun playlistSongs(id: String): List<SongItem> = view.evaluate(id).songs.mapNotNull(songsById::get)

    /** What to play for a playlist, All songs, or [NEW_LIST] (to try New files before adding them): its songs that have a file on this device (SEMANTICS §7). */
    fun tracks(listId: String): List<Track> = (if (listId == NEW_LIST) newSongs else playlistSongs(listId)).mapNotNull { song ->
        localFiles[song.id]?.let { Track(song.id, it, song.title, song.artist, song.durationMs) }
    }

    /** What to play for a combination that is not saved as a playlist. */
    fun tracks(expr: Expr): List<Track> = view.evaluateExpression(expr).songs.mapNotNull(songsById::get).mapNotNull { song ->
        localFiles[song.id]?.let { Track(song.id, it, song.title, song.artist, song.durationMs) }
    }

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

/** List id for playing the New files (not a playlist: never stored or synced). */
const val NEW_LIST = "new"
