package app.setmusicplayer.library

import app.setmusicplayer.core.Command
import app.setmusicplayer.core.CommandResult
import app.setmusicplayer.core.SplitMix64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    private fun open(seed: Long = 1): LibraryStore = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        val store = LibraryStore(tmp.root, scope, "Test", wall = { 1_700_000_000_000 }, rng = SplitMix64(seed), saveDelayMs = 10_000)
        store.load().join()
        store
    }

    private fun LibraryStore.names() = view.value!!.playlists.values.map { it.name }

    @Test
    fun `changes survive a restart before the state is saved`() = runBlocking {
        val first = open()
        assertTrue(first.execute(Command.CreateStaticPlaylist("Gym")) is CommandResult.Ok)
        assertFalse(File(tmp.root, "library/state.json").exists())

        val second = open(seed = 2)
        assertEquals(listOf("Gym"), second.names())
        assertEquals(first.deviceId, second.deviceId)
    }

    @Test
    fun `edits made after merging a snapshot come after its clocks`() = runBlocking {
        val store = open()
        // A snapshot from a device whose clock is far ahead (frozen wall clock here: 1_700_000_000_000).
        val ahead = "1800000000000-0000-otherdev00"
        val snapshot = app.setmusicplayer.core.LibraryState()
        snapshot.playlists["pRemote"] = app.setmusicplayer.core.PlaylistRecord(
            kind = app.setmusicplayer.core.PlaylistKind.STATIC,
            createdAt = ahead,
            name = app.setmusicplayer.core.Register("Gym", ahead),
        )
        store.mergeSnapshot(snapshot)
        val result = store.execute(Command.CreateStaticPlaylist("Run")) as CommandResult.Ok
        assertTrue(app.setmusicplayer.core.Hlc.parse(result.ops.single().c).millis >= 1_800_000_000_000)
    }

    @Test
    fun `flush saves state and device files`() = runBlocking {
        val first = open()
        first.execute(Command.CreateStaticPlaylist("Gym"))
        first.flush()
        assertTrue(File(tmp.root, "library/state.json").exists())
        assertTrue(File(tmp.root, "device.json").readText().contains("lastHlc"))

        val second = open()
        assertEquals(listOf("Gym"), second.names())
        // New clocks come after the ones already used, even with a frozen wall clock.
        second.execute(Command.CreateStaticPlaylist("Run"))
        assertEquals(setOf("Gym", "Run"), second.names().toSet())
    }

    @Test
    fun `a failed command writes nothing`() = runBlocking {
        val store = open()
        val result = store.execute(Command.CreateStaticPlaylist("   "))
        assertEquals("blank_name", (result as CommandResult.Failed).error.code)
        assertFalse(File(tmp.root, "library/outbox.jsonl").exists() && File(tmp.root, "library/outbox.jsonl").length() > 0)
    }

    @Test
    fun `a damaged state file is set aside and the outbox still applies`() = runBlocking {
        open().execute(Command.CreateStaticPlaylist("Gym"))
        File(tmp.root, "library/state.json").apply { parentFile!!.mkdirs(); writeText("{not json") }

        val store = open()
        assertEquals(listOf("Gym"), store.names())
        assertTrue(File(tmp.root, "library/state.corrupt.json").exists())
    }
}
