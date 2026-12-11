package app.setmusicplayer.sync

import app.setmusicplayer.core.Command
import app.setmusicplayer.core.SongMeta
import app.setmusicplayer.core.SplitMix64
import app.setmusicplayer.library.FileIndex
import app.setmusicplayer.library.FileOwner
import app.setmusicplayer.library.LibraryStore
import app.setmusicplayer.library.ScannedFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class AudioSyncTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val drive = FakeDrive()
    private val song = "s1"
    private val meta = SongMeta("Paper Planes", "Northbound", 180_000, "mp3", "paper.mp3")
    private val audio = "fake mp3 bytes".toByteArray()

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    /** Phone storage in memory. */
    private class FakeLocal : LocalAudio {
        val files = LinkedHashMap<String, ByteArray>()

        override fun open(key: String) = ByteArrayInputStream(files.getValue(key))

        override fun write(fileName: String, write: (OutputStream) -> Unit): ScannedFile {
            val bytes = ByteArrayOutputStream().also(write).toByteArray()
            val key = "content://media/external/audio/media/${files.size + 100}"
            files[key] = bytes
            return ScannedFile(key, fileName, bytes.size.toLong(), 1, 1, "t", "a", 1)
        }

        override fun delete(key: String) {
            files.remove(key)
        }
    }

    private inner class Device(name: String, seed: Long) {
        val dir = tmp.newFolder(name)
        val store = runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
            LibraryStore(dir, scope, name, rng = SplitMix64(seed), saveDelayMs = 10_000).also { it.load().join() }
        }
        val index = FileIndex(dir.resolve("files/index.json")).also { it.load() }
        val local = FakeLocal()
        var scanned = true
        val audioSync = AudioSync(drive, { store.view.value }, index, local) { scanned }
        val engine = SyncEngine(drive, store, SyncStateFile(dir.resolve("sync/sync.json")), name, "android", audioSync)

        fun sync() = runBlocking { engine.sync() }

        /** A file of the user's own, already fingerprinted. */
        fun userFile(): String {
            val key = "content://media/external/audio/media/1"
            local.files[key] = audio
            index.applyScan(listOf(ScannedFile(key, "paper.mp3", audio.size.toLong(), 1, 1, "Paper Planes", "Northbound", 1)))
            index.setSongId(key, song)
            index.publish()
            return key
        }
    }

    private fun songsOnDrive() = drive.entries.values.filter { it.file.songId != null }

    @Test
    fun `a marked song uploads once, downloads elsewhere, and unmarking cleans up`() {
        val phone = Device("phone", 1)
        val userKey = phone.userFile()
        runBlocking { phone.store.execute(Command.MarkSong(song, meta)) }
        phone.sync()
        assertEquals(1, songsOnDrive().size)
        assertEquals("$song.mp3", songsOnDrive().single().file.name)

        val pc = Device("pc", 2)
        pc.scanned = false
        pc.sync()
        assertTrue("no download before the scan barrier", pc.local.files.isEmpty())
        pc.scanned = true
        pc.sync()
        val copy = pc.index.entries.value.single()
        assertEquals(FileOwner.APP, copy.owner)
        assertEquals(song, copy.songId)
        assertEquals(String(audio), String(pc.local.files.getValue(copy.key)))
        phone.sync()
        assertEquals("still uploaded only once", 1, songsOnDrive().size)

        runBlocking { phone.store.execute(Command.UnmarkSong(song)) }
        phone.sync()
        assertTrue(songsOnDrive().isEmpty())
        assertTrue("the user's own file is kept", userKey in phone.local.files)
        pc.sync()
        assertTrue("the downloaded copy is removed", pc.local.files.isEmpty())
        assertNull(pc.index.entries.value.firstOrNull())
    }

    @Test
    fun `an old copy on the phone is reused instead of downloaded`() {
        val pc = Device("pc", 2)
        pc.userFile()
        runBlocking { pc.store.execute(Command.MarkSong(song, meta)) }
        pc.sync()

        val phone = Device("phone", 1)
        phone.userFile() // the same file, never marked on the phone
        phone.sync()
        assertEquals(1, phone.local.files.size)
        assertEquals(FileOwner.USER, phone.index.entries.value.single().owner)
    }
}
