package app.setmusicplayer.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConflictsTest {
    private fun c(ms: Long, device: String) = Hlc.format(1_700_000_000_000 + ms, 0, device)

    private fun meta(title: String, artist: String = "Band") = SongMeta(title, artist, 1000, "mp3", "$title.mp3")

    private fun view(vararg ops: Op) = LibraryView(LibraryState().also { Merge.applyAll(it, ops.toList()) })

    @Test
    fun `same playlist name from two devices numbers both`() {
        val v = view(
            Op.PlaylistCreate(c(1, "phone00000"), "p1", PlaylistKind.STATIC, "Gym"),
            Op.PlaylistCreate(c(2, "pc00000000"), "p2", PlaylistKind.STATIC, "gym "),
            Op.PlaylistCreate(c(3, "pc00000000"), "p3", PlaylistKind.STATIC, "Gym 1"),
        )
        assertEquals(
            listOf(Command.RenamePlaylist("p1", "Gym 2"), Command.RenamePlaylist("p2", "gym 3")),
            Conflicts.resolve(v),
        )
    }

    @Test
    fun `duplicates made on one device are left alone`() {
        val v = view(
            Op.PlaylistCreate(c(1, "phone00000"), "p1", PlaylistKind.STATIC, "Gym"),
            Op.PlaylistCreate(c(2, "phone00000"), "p2", PlaylistKind.STATIC, "Gym"),
            Op.SongMark(c(3, "phone00000"), "s1", meta("Intro")),
            Op.SongMark(c(4, "phone00000"), "s2", meta("Intro")),
        )
        assertTrue(Conflicts.resolve(v).isEmpty())
    }

    @Test
    fun `different recordings with the same title from two devices are numbered, not merged`() {
        val ops = listOf(
            Op.SongMark(c(1, "phone00000"), "s1", meta("Intro")),
            Op.SongMark(c(2, "pc00000000"), "s2", meta("Intro")),
            Op.SongMark(c(3, "pc00000000"), "s3", meta("Intro", artist = "Other band")),
        )
        val state = LibraryState().also { Merge.applyAll(it, ops) }
        val renames = Conflicts.resolve(LibraryView(state))
        assertEquals(listOf(Command.RenameSong("s1", "Intro 1"), Command.RenameSong("s2", "Intro 2")), renames)

        // Applied, the clash is gone and both songs are still marked.
        Merge.applyAll(state, renames.map { r -> r as Command.RenameSong; Op.SongRename(c(5, "phone00000"), r.song, r.title) })
        val after = LibraryView(state)
        assertEquals("Intro 1", after.songs.getValue("s1").meta!!.title)
        assertEquals(3, after.allSongs.size)
        assertTrue(Conflicts.resolve(after).isEmpty())
    }

    @Test
    fun `a rename survives a round trip through the file format`() {
        val op = Op.SongRename(c(1, "phone00000"), "s1", "Intro 1")
        assertEquals(op, Codec.decodeOp(Codec.encodeOp(op)))
        val state = LibraryState().also { Merge.applyAll(it, listOf(Op.SongMark(c(0, "pc00000000"), "s1", meta("Intro")), op)) }
        val back = Codec.decodeStateFile(Codec.encodeStateFile(state))
        assertEquals("Intro 1", LibraryView(back).songs.getValue("s1").meta!!.title)
    }
}
