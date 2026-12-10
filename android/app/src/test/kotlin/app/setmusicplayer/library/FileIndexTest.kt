package app.setmusicplayer.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileIndexTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(key: String, size: Long = 100, mtime: Long = 1, addedAt: Long = 1) =
        ScannedFile(key, "$key.mp3", size, mtime, addedAt, key, "", 1000)

    @Test
    fun `unchanged files keep their fingerprint, changed ones lose it, missing ones go`() {
        val index = FileIndex(File(tmp.root, "index.json")).apply { load() }
        assertEquals(listOf("a", "b", "c"), index.applyScan(listOf(file("a"), file("b"), file("c"))).map { it.key })
        index.setSongId("a", "A")
        index.setSongId("b", "B")
        index.setSongId("c", "C")

        val pending = index.applyScan(listOf(file("a"), file("b", size = 200), file("d")))

        assertEquals(listOf("b", "d"), pending.map { it.key })
        val byKey = index.entries.value.associateBy { it.key }
        assertEquals(setOf("a", "b", "d"), byKey.keys)
        assertEquals("A", byKey.getValue("a").songId)
        assertNull(byKey.getValue("b").songId)
    }

    @Test
    fun `save and load round-trip`() {
        val path = File(tmp.root, "files/index.json")
        FileIndex(path).apply {
            load()
            applyScan(listOf(file("a"), file("b")))
            setSongId("a", "A")
            save()
        }
        val loaded = FileIndex(path).apply { load() }
        assertEquals(listOf("A", null), loaded.entries.value.map { it.songId })
        assertEquals(listOf(FileOwner.USER, FileOwner.USER), loaded.entries.value.map { it.owner })
    }

    @Test
    fun `a damaged index only costs re-fingerprinting`() {
        val path = File(tmp.root, "index.json").apply { writeText("[]") }
        val index = FileIndex(path).apply { load() }
        assertEquals(emptyList<FileEntry>(), index.entries.value)
    }
}
