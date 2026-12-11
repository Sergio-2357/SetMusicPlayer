package app.setmusicplayer.sync

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.data.JsonFiles
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File

/** `sync/sync.json` (FORMAT §7.1): what this device knows about Drive. */
data class SyncState(
    /** root, ops, snapshots, songs, devices (and plays, added on first use) → Drive folder id. Empty until bootstrap. */
    val folders: Map<String, String> = emptyMap(),
    val changesPageToken: String? = null,
    /** Highest seq of each device whose ops are merged here. */
    val applied: Map<String, Long> = emptyMap(),
    /** Last seq this device reserved for an upload (may be ahead of applied after a failure). */
    val lastSeq: Long = 0,
    val ownSnapshotSeq: Long = 0,
    /** songId → Drive file id of its audio. */
    val driveSongs: Map<String, String> = emptyMap(),
    /** When devices/<me>.json was last written (ms). */
    val deviceWrittenAt: Long = 0,
    /** Every device's plays/ file was read once (later changes come through the feed). */
    val playsListed: Boolean = false,
) {
    val bootstrapped: Boolean get() = changesPageToken != null && folders.keys.containsAll(FOLDERS + "root")

    companion object {
        val FOLDERS = listOf("ops", "snapshots", "songs", "devices")
    }
}

class SyncStateFile(private val file: File) {
    fun load(): SyncState {
        val o = JsonFiles.read(file)?.jsonObject ?: return SyncState()
        fun longs(k: String) = (o[k] as? JsonObject)?.mapValues { it.value.jsonPrimitive.long } ?: emptyMap()
        fun strings(k: String) = (o[k] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
        fun long(k: String) = (o[k] as? JsonPrimitive)?.long ?: 0
        return SyncState(
            folders = strings("driveFolders"),
            changesPageToken = (o["changesPageToken"] as? JsonPrimitive)?.contentOrNull,
            applied = longs("applied"),
            lastSeq = long("lastSeq"),
            ownSnapshotSeq = long("ownSnapshotSeq"),
            driveSongs = strings("driveSongs"),
            deviceWrittenAt = long("deviceWrittenAt"),
            playsListed = (o["playsListed"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    fun save(s: SyncState) {
        JsonFiles.write(
            file,
            JsonObject(
                linkedMapOf<String, JsonElement>(
                    "format" to JsonPrimitive(FORMAT_VERSION),
                    "driveFolders" to JsonObject(s.folders.mapValues { JsonPrimitive(it.value) }),
                    "changesPageToken" to (s.changesPageToken?.let(::JsonPrimitive) ?: JsonNull),
                    "applied" to JsonObject(s.applied.mapValues { JsonPrimitive(it.value) }),
                    "lastSeq" to JsonPrimitive(s.lastSeq),
                    "ownSnapshotSeq" to JsonPrimitive(s.ownSnapshotSeq),
                    "driveSongs" to JsonObject(s.driveSongs.mapValues { JsonPrimitive(it.value) }),
                    "deviceWrittenAt" to JsonPrimitive(s.deviceWrittenAt),
                    "playsListed" to JsonPrimitive(s.playsListed),
                ),
            ),
        )
    }

    /** Forgets Drive entirely (sign-out). */
    fun clear() {
        file.delete()
    }
}
