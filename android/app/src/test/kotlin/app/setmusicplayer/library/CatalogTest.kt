package app.setmusicplayer.library

import app.setmusicplayer.core.Command
import app.setmusicplayer.core.CommandResult
import app.setmusicplayer.core.Commands
import app.setmusicplayer.core.HlcClock
import app.setmusicplayer.core.LibraryState
import app.setmusicplayer.core.LibraryView
import app.setmusicplayer.core.Merge
import app.setmusicplayer.core.SplitMix64
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogTest {
    private val state = LibraryState()
    private var wall = 1_700_000_000_000L
    private val commands = Commands(HlcClock("dev0000001", { wall++ }), SplitMix64(7))

    private fun run(cmd: Command): CommandResult.Ok {
        val result = commands.execute(LibraryView(state), cmd) as CommandResult.Ok
        Merge.applyAll(state, result.ops)
        return result
    }

    private fun entry(key: String, songId: String?, addedAt: Long, title: String = "", name: String = "$key.mp3") =
        FileEntry(key, name, 10, 1, addedAt, title, "Artist", 61_000, songId, FileOwner.USER)

    @Test
    fun `new songs are unmarked fingerprinted files, newest first, one per song`() {
        val files = listOf(
            entry("old", "s1", addedAt = 1, title = "Old"),
            entry("copy", "s1", addedAt = 5, title = "Copy"),
            entry("fresh", "s2", addedAt = 3, title = "Fresh"),
            entry("pending", null, addedAt = 9),
        )
        val catalog = Catalog(LibraryView(state), files)
        assertEquals(listOf("s1" to "Copy", "s2" to "Fresh"), catalog.newSongs.map { it.id to it.title })

        run(Command.MarkSong("s1", catalog.candidateMeta("s1")!!))
        val after = Catalog(LibraryView(state), files)
        assertEquals(listOf("s2"), after.newSongs.map { it.id })
        assertEquals(listOf("s1"), after.allSongs.map { it.id })
        assertEquals("Copy", after.song("s1")!!.title)
    }

    @Test
    fun `candidate metadata falls back to the file name`() {
        val catalog = Catalog(LibraryView(state), listOf(entry("k", "s1", 1, title = " ", name = "Callum Scott - Dancing.MP3")))
        val meta = catalog.candidateMeta("s1")!!
        assertEquals("Callum Scott - Dancing", meta.title)
        assertEquals("mp3", meta.ext)
        assertEquals("Callum Scott - Dancing.MP3", meta.originalName)
        assertEquals(61_000, meta.durationMs)
    }

    @Test
    fun `playlists list songs in order and search ignores accents and case`() {
        val files = listOf(entry("a", "s1", 1, title = "Canción"), entry("b", "s2", 2, title = "Other"))
        val initial = Catalog(LibraryView(state), files)
        val id = run(Command.CreateStaticPlaylist("Mix")).ops.single().let { (it as app.setmusicplayer.core.Op.PlaylistCreate).pl }
        run(Command.AddSongs(id, listOf(Command.SongToAdd("s2", initial.candidateMeta("s2")), Command.SongToAdd("s1", initial.candidateMeta("s1")))))

        val catalog = Catalog(LibraryView(state), files)
        assertEquals(listOf("s2", "s1"), catalog.playlistSongs(id).map { it.id })
        assertEquals(2, catalog.playlist(id)!!.songCount)
        assertEquals(listOf("s1"), catalog.allSongs.search("CANCION").map { it.id })
        assertEquals(listOf(id), catalog.playlists.searchPlaylists("mi").map { it.id })
    }

    @Test
    fun `playlists are ordered by listens, then by name`() {
        val files = listOf(entry("a", "s1", 1), entry("b", "s2", 2))
        val initial = Catalog(LibraryView(state), files)
        fun create(name: String, vararg songs: String) = run(Command.CreateStaticPlaylist(name)).ops.single()
            .let { (it as app.setmusicplayer.core.Op.PlaylistCreate).pl }
            .also { id -> if (songs.isNotEmpty()) run(Command.AddSongs(id, songs.map { Command.SongToAdd(it, initial.candidateMeta(it)) })) }
        create("A")
        create("B", "s1")
        create("C", "s2")
        val names = { w: Map<String, Double> -> Catalog(LibraryView(state), files, w).playlists.map { it.name } }
        assertEquals(listOf("A", "B", "C"), names(emptyMap()))
        assertEquals(listOf("C", "B", "A"), names(mapOf("s1" to 1.0, "s2" to 2.0)))

        create("D", "s1", "s2") // 3 / |D|^(1/k): 1.5 for k = 1, about 2.12 for k = 2; C is 2
        val w = mapOf("s1" to 1.0, "s2" to 2.0)
        val ranked = { k: Double -> Catalog(LibraryView(state), files, w, k).playlists.map { it.name } }
        assertEquals(listOf("C", "D", "B", "A"), ranked(1.0))
        assertEquals(listOf("D", "C", "B", "A"), ranked(2.0))
    }
}
