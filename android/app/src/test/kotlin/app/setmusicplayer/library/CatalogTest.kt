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
}
