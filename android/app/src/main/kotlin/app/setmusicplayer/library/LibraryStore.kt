package app.setmusicplayer.library

import app.setmusicplayer.core.Codec
import app.setmusicplayer.core.Command
import app.setmusicplayer.core.CommandResult
import app.setmusicplayer.core.Commands
import app.setmusicplayer.core.Conflicts
import app.setmusicplayer.core.HlcClock
import app.setmusicplayer.core.LibraryState
import app.setmusicplayer.core.LibraryView
import app.setmusicplayer.core.Merge
import app.setmusicplayer.core.Op
import app.setmusicplayer.core.RandomSource
import app.setmusicplayer.core.SecureRandomSource
import app.setmusicplayer.data.DeviceInfo
import app.setmusicplayer.data.JsonFiles
import app.setmusicplayer.data.OutboxFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns the library state (SYNC §1). Every mutation runs on one dedicated
 * thread, so there are no locks. Everyone else reads immutable [LibraryView]s.
 *
 * Write path: command → ops → outbox (fsync) → state → new view → debounced save.
 */
class LibraryStore(
    private val dir: File,
    private val scope: CoroutineScope,
    private val deviceName: String,
    private val wall: () -> Long = System::currentTimeMillis,
    private val rng: RandomSource = SecureRandomSource(),
    private val saveDelayMs: Long = 2000,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "library") }.asCoroutineDispatcher()
    private val deviceFile = File(dir, "device.json")
    private val stateFile = File(dir, "library/state.json")
    private val outbox = OutboxFile(File(dir, "library/outbox.jsonl"))

    private lateinit var device: DeviceInfo
    private lateinit var clock: HlcClock
    private lateinit var commands: Commands
    private var state = LibraryState()
    private var saveJob: Job? = null

    private val _view = MutableStateFlow<LibraryView?>(null)

    /** Null until [load] has run. */
    val view: StateFlow<LibraryView?> = _view.asStateFlow()

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits after every local change (the sync scheduler listens to it). */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    /** Loads state.json, then re-applies the outbox (SYNC §1). Call once at startup. */
    fun load(): Job = scope.launch(dispatcher) {
        device = DeviceInfo.loadOrCreate(deviceFile, deviceName, rng)
        state = try {
            JsonFiles.read(stateFile)?.let(Codec::decodeStateFile) ?: LibraryState()
        } catch (e: Exception) {
            // Keep the damaged file for inspection; the outbox and (later) Drive rebuild the state.
            stateFile.renameTo(File(stateFile.parentFile, "state.corrupt.json"))
            LibraryState()
        }
        clock = HlcClock(device.deviceId, wall, device.lastHlc)
        val pending = outbox.readAll()
        Merge.applyAll(state, pending)
        pending.forEach { clock.observe(it.c) }
        commands = Commands(clock, rng)
        publish()
    }

    suspend fun execute(command: Command): CommandResult = withContext(dispatcher) {
        val view = checkNotNull(_view.value) { "library not loaded" }
        val result = commands.execute(view, command)
        if (result is CommandResult.Ok && result.ops.isNotEmpty()) {
            outbox.append(result.ops)
            Merge.applyAll(state, result.ops)
            publish()
            scheduleSave()
            _changes.tryEmit(Unit)
        }
        result
    }

    /** Saves immediately (e.g. when the app goes to the background). */
    suspend fun flush() = withContext(dispatcher) {
        if (_view.value == null) return@withContext
        saveJob?.cancel()
        saveNow()
    }

    val deviceId: String get() = device.deviceId

    // --- sync (SYNC §3): the sync engine's only way in -------------------------------------------

    /** Local ops not yet uploaded, oldest first. */
    suspend fun pendingOps(): List<Op> = withContext(dispatcher) { outbox.readAll() }

    /** Removes the first [count] outbox ops once they are safely on Drive. */
    suspend fun markPushed(count: Int) = withContext(dispatcher) { outbox.removeFirst(count) }

    /** Merges another device's ops. Applying an op twice is harmless. */
    suspend fun mergeRemote(ops: List<Op>) = withContext(dispatcher) {
        if (ops.isEmpty()) return@withContext
        Merge.applyAll(state, ops)
        ops.forEach { clock.observe(it.c) }
        publish()
        scheduleSave()
    }

    /** Merges another device's snapshot (catching up after its old ops were deleted). */
    suspend fun mergeSnapshot(other: LibraryState) = withContext(dispatcher) {
        // Like merged ops (SEMANTICS §1): later local edits must come after every clock seen.
        observeClocks(other)
        Merge.state(state, other)
        publish()
        scheduleSave()
    }

    /** Numbers name clashes between devices (SEMANTICS §12); the renames sync like any edit. */
    suspend fun resolveConflicts() {
        val view = _view.value ?: return
        for (command in Conflicts.resolve(view)) execute(command)
    }

    /** A copy of the full state, for this device's snapshot. */
    suspend fun snapshot(): LibraryState = withContext(dispatcher) { Merge.copy(state) }

    /** The latest clock value this device has seen (for devices/<id>.json). */
    suspend fun clockNow(): String = withContext(dispatcher) { clock.last }

    private fun observeClocks(other: LibraryState) {
        for (song in other.songs.values) {
            song.meta?.let { clock.observe(it.c) }
            song.marked?.let { clock.observe(it.c) }
            song.unmarkedAt?.let(clock::observe)
            song.title?.let { clock.observe(it.c) }
        }
        for (playlist in other.playlists.values) {
            playlist.createdAt?.let(clock::observe)
            playlist.name?.let { clock.observe(it.c) }
            playlist.deleted?.let { clock.observe(it.c) }
            playlist.expr?.let { clock.observe(it.c) }
            for (member in playlist.members.values) {
                member.inReg?.let { clock.observe(it.c) }
                member.pos?.let { clock.observe(it.c) }
            }
        }
    }

    private fun publish() {
        _view.value = LibraryView(state)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch(dispatcher) {
            delay(saveDelayMs)
            saveNow()
        }
    }

    private fun saveNow() {
        device = device.copy(lastHlc = clock.last)
        JsonFiles.write(deviceFile, device.toJson())
        JsonFiles.write(stateFile, Codec.encodeStateFile(state))
    }
}
