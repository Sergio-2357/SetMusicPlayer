package app.setmusicplayer.sync

import app.setmusicplayer.core.Codec
import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.core.FormatException
import app.setmusicplayer.core.UnsupportedFormatException
import app.setmusicplayer.core.Plays
import app.setmusicplayer.library.LibraryStore
import app.setmusicplayer.library.PlayCounts
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/** The audio step of a sync (SYNC §4), kept apart so the metadata sync can be tested alone. */
fun interface AudioTransfer {
    /** Uploads, downloads and deletes audio; returns the updated songId → Drive file id map. */
    suspend fun run(songsFolder: String, driveSongs: Map<String, String>): Map<String, String>
}

enum class SyncOutcome { DONE, NEEDS_APP_UPDATE }

/**
 * One device's side of the sync protocol (spec/SYNC.md): bootstrap, push,
 * pull, play counts, audio, compaction. The same steps run on the PC. Only one sync runs
 * at a time; errors (no network, Drive refusing) propagate and the caller
 * retries later. Nothing here is lost by stopping halfway: every step is
 * idempotent and the outbox is only cleared after a successful upload.
 */
class SyncEngine(
    private val drive: Drive,
    private val library: LibraryStore,
    private val stateFile: SyncStateFile,
    private val deviceName: String,
    private val platform: String,
    private val audio: AudioTransfer? = null,
    private val plays: PlayCounts? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val snapshotEvery: Int = SNAPSHOT_EVERY,
) {
    private val mutex = Mutex()
    private val me: String get() = library.deviceId

    suspend fun sync(): SyncOutcome = mutex.withLock {
        var s = stateFile.load()
        try {
            if (!s.bootstrapped) s = bootstrap(s)
            s = push(s)
            s = pull(s)
            // Both sides may have had a "Gym": number them now; pushed next round.
            library.resolveConflicts()
            s = syncPlays(s)
            audio?.let { s = save(s.copy(driveSongs = it.run(s.folders.getValue("songs"), s.driveSongs))) }
            s = compact(s)
            if (now() - s.deviceWrittenAt > HOUR_MS) s = writeDevice(s)
            SyncOutcome.DONE
        } catch (e: UnsupportedFormatException) {
            SyncOutcome.NEEDS_APP_UPDATE
        }
    }

    // --- §2 bootstrap ------------------------------------------------------------------------------

    private suspend fun bootstrap(start: SyncState): SyncState {
        val root = drive.find(null, ROOT) ?: drive.createFolder(null, ROOT)
        val folders = mutableMapOf("root" to root.id)
        for (name in SyncState.FOLDERS) folders[name] = (drive.find(root.id, name) ?: drive.createFolder(root.id, name)).id
        val format = drive.find(root.id, FORMAT_FILE)
        if (format == null) {
            drive.createJson(root.id, FORMAT_FILE, """{"format":$FORMAT_VERSION}""")
        } else {
            Codec.checkFormat(Json.parseToJsonElement(drive.readJson(format.id)) as JsonObject)
        }
        // Take the token first: anything created while we list shows up in the next pull.
        val token = drive.startPageToken()
        var s = save(start.copy(folders = folders))

        val applied = s.applied.toMutableMap()
        for (file in drive.list(folders.getValue("snapshots"))) {
            val snapshot = readSnapshot(file) ?: continue
            library.mergeSnapshot(snapshot.state)
            snapshot.covers.forEach { (d, n) -> if (n > (applied[d] ?: 0)) applied[d] = n }
        }
        val batches = drive.list(folders.getValue("ops")).mapNotNull { f -> opsName(f.name)?.let { f to it } }
            .filter { (_, ds) -> ds.second > (applied[ds.first] ?: 0) }
            .sortedWith(compareBy({ it.second.first }, { it.second.second }))
        for ((file, ds) in batches) {
            val batch = readBatch(file) ?: continue
            library.mergeRemote(batch.ops)
            if (ds.second > (applied[ds.first] ?: 0)) applied[ds.first] = ds.second
        }
        val songs = oldestPerSong(drive.list(folders.getValue("songs")))
        s = save(
            s.copy(
                applied = applied,
                lastSeq = maxOf(s.lastSeq, applied[me] ?: 0),
                driveSongs = songs,
                changesPageToken = token,
            ),
        )
        return writeDevice(s)
    }

    // --- §3.1 push ---------------------------------------------------------------------------------

    private suspend fun push(start: SyncState): SyncState {
        val ops = library.pendingOps()
        if (ops.isEmpty()) return start
        // Reserve the seq before uploading: if the upload succeeds but the answer is
        // lost, the retry uses a new seq (a harmless duplicate, never a clash).
        val seq = start.lastSeq + 1
        var s = save(start.copy(lastSeq = seq))
        val json = Codec.encodeBatch(Codec.Batch(me, seq, ops)).toString()
        drive.createJson(s.folders.getValue("ops"), opsFileName(me, seq), json)
        library.markPushed(ops.size)
        s = save(s.copy(applied = s.applied + (me to seq)))
        return s
    }

    // --- §3.2 pull ---------------------------------------------------------------------------------

    private suspend fun pull(start: SyncState): SyncState {
        var s = start
        var token = checkNotNull(s.changesPageToken)
        val opsFolder = s.folders.getValue("ops")
        val snapshotsFolder = s.folders.getValue("snapshots")
        val songsFolder = s.folders.getValue("songs")
        val playsFolder = s.folders["plays"]
        while (true) {
            val page = drive.changes(token)
            val applied = s.applied.toMutableMap()
            val songs = s.driveSongs.toMutableMap()
            // Ops of one device are written one after another, so the feed lists
            // them in seq order; merging is idempotent and order-free anyway.
            for (change in page.changes) {
                val file = change.file
                if (change.removed || file == null || file.trashed) {
                    songs.entries.removeAll { it.value == change.fileId }
                    continue
                }
                when {
                    opsFolder in file.parents -> {
                        val (device, seq) = opsName(file.name) ?: continue
                        if (device == me) continue
                        val batch = readBatch(file) ?: continue
                        library.mergeRemote(batch.ops)
                        if (seq > (applied[device] ?: 0)) applied[device] = seq
                    }
                    snapshotsFolder in file.parents -> {
                        val snapshot = readSnapshot(file) ?: continue
                        if (snapshot.device == me) continue
                        library.mergeSnapshot(snapshot.state)
                        snapshot.covers.forEach { (d, n) -> if (d != me && n > (applied[d] ?: 0)) applied[d] = n }
                    }
                    playsFolder != null && playsFolder in file.parents -> {
                        if (file.name == "$me.json") continue
                        readPlays(file)?.let { plays?.replace(it, me) }
                    }
                    songsFolder in file.parents -> {
                        val id = file.songId ?: continue
                        val known = songs.putIfAbsent(id, file.id)
                        // Two devices uploaded the same song: the feed lists the newer one
                        // later, so it goes (SYNC §4). Another device may delete it first.
                        if (known != null && known != file.id) {
                            try {
                                drive.delete(file.id)
                            } catch (_: IOException) {
                            }
                        }
                    }
                }
            }
            token = page.nextPageToken ?: page.newStartPageToken ?: token
            s = save(s.copy(applied = applied, driveSongs = songs, changesPageToken = token))
            if (page.nextPageToken == null) return s
        }
    }

    // --- §3.3 play counts (SEMANTICS §15) ---------------------------------------------------------

    /**
     * Reads every other device's `plays/<id>.json` once (devices that synced before play
     * counts existed have not seen them in the changes feed), then uploads this device's
     * own file if a listen happened since the last upload.
     */
    private suspend fun syncPlays(start: SyncState): SyncState {
        val counts = plays ?: return start
        var s = start
        val folder = s.folders["plays"] ?: run {
            val root = s.folders.getValue("root")
            val id = (drive.find(root, PLAYS) ?: drive.createFolder(root, PLAYS)).id
            s = save(s.copy(folders = s.folders + ("plays" to id)))
            id
        }
        if (!s.playsListed) {
            for (file in drive.list(folder)) {
                if (file.name != "$me.json") readPlays(file)?.let { counts.replace(it, me) }
            }
            s = save(s.copy(playsListed = true))
        }
        val (json, version) = counts.pendingUpload(me) ?: return s
        val existing = drive.find(folder, "$me.json")
        if (existing == null) drive.createJson(folder, "$me.json", json) else drive.updateJson(existing.id, json)
        counts.markUploaded(version)
        return s
    }

    // --- §5 compaction -----------------------------------------------------------------------------

    private suspend fun compact(start: SyncState): SyncState {
        val mine = start.applied[me] ?: 0
        if (mine - start.ownSnapshotSeq < snapshotEvery) return start
        val folder = start.folders.getValue("snapshots")
        val json = Codec.encodeSnapshot(Codec.Snapshot(me, start.applied, library.snapshot())).toString()
        val existing = drive.find(folder, "$me.json")
        if (existing == null) drive.createJson(folder, "$me.json", json) else drive.updateJson(existing.id, json)
        val s = save(start.copy(ownSnapshotSeq = mine))
        val cutoff = now() - KEEP_OPS_MS
        for (file in drive.list(start.folders.getValue("ops"))) {
            val (device, seq) = opsName(file.name) ?: continue
            if (device == me && seq <= mine && file.createdTime < cutoff) drive.delete(file.id)
        }
        return s
    }

    // --- helpers -----------------------------------------------------------------------------------

    private suspend fun writeDevice(start: SyncState): SyncState {
        val folder = start.folders.getValue("devices")
        val json = JsonObject(
            linkedMapOf(
                "format" to JsonPrimitive(FORMAT_VERSION),
                "name" to JsonPrimitive(deviceName),
                "platform" to JsonPrimitive(platform),
                "lastSync" to JsonPrimitive(library.clockNow()),
            ),
        ).toString()
        val existing = drive.find(folder, "$me.json")
        if (existing == null) drive.createJson(folder, "$me.json", json) else drive.updateJson(existing.id, json)
        return save(start.copy(deviceWrittenAt = now()))
    }

    /** A batch, or null if it is damaged (skipped; it can never become readable). Newer formats throw. */
    private suspend fun readBatch(file: RemoteFile): Codec.Batch? = try {
        Codec.decodeBatch(Json.parseToJsonElement(drive.readJson(file.id)))
    } catch (e: UnsupportedFormatException) {
        throw e
    } catch (e: FormatException) {
        null
    } catch (e: IllegalArgumentException) { // not JSON at all
        null
    }

    private suspend fun readSnapshot(file: RemoteFile): Codec.Snapshot? = try {
        Codec.decodeSnapshot(Json.parseToJsonElement(drive.readJson(file.id)))
    } catch (e: UnsupportedFormatException) {
        throw e
    } catch (e: FormatException) {
        null
    } catch (e: IllegalArgumentException) { // not JSON at all
        null
    }

    /** Another device's play counts, or null if the file is damaged or from a newer format. */
    private suspend fun readPlays(file: RemoteFile): Plays.File? = try {
        Plays.decodeFile(Json.parseToJsonElement(drive.readJson(file.id)))
    } catch (e: FormatException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun save(s: SyncState): SyncState = s.also(stateFile::save)

    companion object {
        const val ROOT = "SetMusicPlayer"
        const val FORMAT_FILE = "format.json"
        const val PLAYS = "plays"
        const val SNAPSHOT_EVERY = 200
        const val KEEP_OPS_MS = 30L * 24 * 3600 * 1000
        const val HOUR_MS = 3600L * 1000

        fun opsFileName(device: String, seq: Long) = "$device-${seq.toString().padStart(8, '0')}.json"

        /** `<device>-<seq>.json` → (device, seq), or null for any other name. */
        fun opsName(name: String): Pair<String, Long>? {
            val m = Regex("""^(.+)-(\d{8,})\.json$""").matchEntire(name) ?: return null
            return m.groupValues[1] to m.groupValues[2].toLong()
        }

        /** songId → id of its oldest Drive file (SYNC §4: duplicates keep the oldest). */
        fun oldestPerSong(files: List<RemoteFile>): Map<String, String> =
            files.filter { it.songId != null }.groupBy { it.songId!! }.mapValues { (_, fs) -> fs.minBy { it.createdTime }.id }
    }
}
