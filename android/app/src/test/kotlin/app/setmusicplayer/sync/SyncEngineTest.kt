package app.setmusicplayer.sync

import app.setmusicplayer.core.Command
import app.setmusicplayer.core.Plays
import app.setmusicplayer.core.SplitMix64
import app.setmusicplayer.library.LibraryStore
import app.setmusicplayer.library.PlayCounts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class SyncEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private var time = 1_700_000_000_000
    private val drive = FakeDrive { time }

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    private inner class Device(name: String, seed: Long, snapshotEvery: Int = SyncEngine.SNAPSHOT_EVERY) {
        val dir = tmp.newFolder(name)
        val store: LibraryStore = runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
            LibraryStore(dir, scope, name, wall = { time }, rng = SplitMix64(seed), saveDelayMs = 10_000).also { it.load().join() }
        }
        val stateFile = SyncStateFile(dir.resolve("sync/sync.json"))
        val plays = PlayCounts(dir.resolve("plays.json"))
        val engine = SyncEngine(drive, store, stateFile, name, "android", plays = plays, now = { time }, snapshotEvery = snapshotEvery)

        fun weights() = Plays.weights(plays.state.value.byDevice(store.deviceId))

        fun sync() = runBlocking { assertEquals(SyncOutcome.DONE, engine.sync()) }

        fun run(c: Command) = runBlocking { store.execute(c) }

        fun names() = store.view.value!!.playlists.values.map { it.name }.sorted()

        fun idOf(name: String) = store.view.value!!.playlists.values.first { it.name == name }.id
    }

    @Test
    fun `edits travel both ways and the outbox empties`() {
        val phone = Device("phone", 1)
        val pc = Device("pc", 2)
        phone.run(Command.CreateStaticPlaylist("Gym"))
        phone.sync()
        assertTrue(runBlocking { phone.store.pendingOps() }.isEmpty())

        pc.sync() // bootstrap: finds the folders and the phone's ops
        assertEquals(listOf("Gym"), pc.names())

        pc.run(Command.RenamePlaylist(pc.idOf("Gym"), "Gym 2"))
        pc.run(Command.CreateStaticPlaylist("Chill"))
        pc.sync()
        phone.sync() // pull through the change feed (several pages)
        assertEquals(listOf("Chill", "Gym 2"), phone.names())
        assertEquals(1, drive.entries.values.count { it.file.name == SyncEngine.ROOT })
    }

    @Test
    fun `same-named playlists from two devices are numbered, none deleted`() {
        val phone = Device("phone", 1)
        val pc = Device("pc", 2)
        phone.run(Command.CreateStaticPlaylist("Gym"))
        pc.run(Command.CreateStaticPlaylist("Gym"))
        phone.sync()
        pc.sync() // sees both, renames, and (next round) pushes the renames
        pc.sync()
        phone.sync()
        assertEquals(listOf("Gym 1", "Gym 2"), phone.names())
        assertEquals(listOf("Gym 1", "Gym 2"), pc.names())
    }

    @Test
    fun `a lost upload answer only causes a harmless duplicate`() {
        val phone = Device("phone", 1)
        val pc = Device("pc", 2)
        phone.sync()
        phone.run(Command.CreateStaticPlaylist("Gym"))
        drive.failNext = "createJson"
        drive.afterWork = true // the file is written, but the phone hears an error
        try {
            phone.sync()
            fail("expected the sync to fail")
        } catch (e: IOException) {
            // retried later
        }
        assertEquals(1, runBlocking { phone.store.pendingOps() }.size)
        phone.sync() // uploads the same ops again under a new seq
        assertTrue(runBlocking { phone.store.pendingOps() }.isEmpty())
        pc.sync()
        assertEquals(listOf("Gym"), pc.names())
        assertEquals(2, drive.files(drive.entries.values.first { it.file.name == "ops" }.file.id).size)
    }

    @Test
    fun `compaction keeps late devices complete`() {
        val phone = Device("phone", 1, snapshotEvery = 2)
        for (name in listOf("A", "B", "C")) {
            phone.run(Command.CreateStaticPlaylist(name))
            phone.sync()
        }
        time += SyncEngine.KEEP_OPS_MS + 1
        phone.run(Command.CreateStaticPlaylist("D"))
        phone.sync() // snapshot covers 4 batches; the three old ones are deleted
        val opsFolder = drive.entries.values.first { it.file.name == "ops" }.file.id
        assertEquals(1, drive.files(opsFolder).size)

        val late = Device("tablet", 3)
        late.sync()
        assertEquals(listOf("A", "B", "C", "D"), late.names())
    }

    @Test
    fun `sync state survives a restart`() {
        val phone = Device("phone", 1)
        phone.sync()
        val saved = phone.stateFile.load()
        assertTrue(saved.bootstrapped)
        val calls = drive.entries.size
        phone.sync() // no second bootstrap: nothing new is created
        assertEquals(calls, drive.entries.size)
    }

    @Test
    fun `play counts travel in their own files and both devices weigh songs the same`() {
        val phone = Device("phone", 1)
        val pc = Device("pc", 2)
        phone.plays.record("s1", Plays.EPOCH_MS)
        phone.sync()
        pc.plays.record("s2", Plays.EPOCH_MS + Plays.HALF_LIFE_MS)
        pc.sync() // first sync: lists the phone's file
        phone.sync() // later syncs: the changes feed brings the pc's file
        assertEquals(mapOf("s1" to 1.0, "s2" to 2.0), phone.weights())
        assertEquals(phone.weights(), pc.weights())

        phone.plays.record("s1", Plays.EPOCH_MS + Plays.HALF_LIFE_MS)
        phone.sync()
        pc.sync()
        assertEquals(3.0, pc.weights().getValue("s1"), 1e-9)
        assertEquals(1, drive.files(phone.stateFile.load().folders.getValue("plays")).count { it.name == "${phone.store.deviceId}.json" })
    }
}
