package app.setmusicplayer.library

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.core.PlayStat
import app.setmusicplayer.core.Plays
import app.setmusicplayer.data.JsonFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File

/** Every device's counts: this device's own ([mine]) and the others' by device id. */
data class PlayCountsState(val mine: Map<String, PlayStat>, val others: Map<String, Map<String, PlayStat>>) {
    /** device → songId → stat, with this device as [me]. */
    fun byDevice(me: String): Map<String, Map<String, PlayStat>> = others + (me to mine)
}

/**
 * Listens per song (SEMANTICS §15), kept in `plays.json` (FORMAT §7): this
 * device's own counters, plus the latest copy of every other device's
 * `plays/<deviceId>.json` from Drive. Only this device changes its own part;
 * the others are replaced whole. Thread-safe.
 */
class PlayCounts(private val file: File) {
    private var mine: Map<String, PlayStat> = emptyMap()
    private var others: Map<String, Map<String, PlayStat>> = emptyMap()

    /** Bumped on every listen; [uploaded] is the version last sent to Drive. */
    private var version = 0L
    private var uploaded = 0L

    private val _state = MutableStateFlow(PlayCountsState(emptyMap(), emptyMap()))
    val state: StateFlow<PlayCountsState> = _state

    init {
        load()
    }

    /** One listen of [songId] at [at] (Unix ms). */
    @Synchronized
    fun record(songId: String, at: Long) {
        mine = mine + (songId to Plays.record(mine[songId], at))
        version++
        changed()
    }

    /** This device's file for Drive ([me] is its id) and its version, or null if Drive is up to date. */
    @Synchronized
    fun pendingUpload(me: String): Pair<String, Long>? =
        if (version == uploaded) null else Plays.encodeFile(Plays.File(me, mine)).toString() to version

    @Synchronized
    fun markUploaded(version: Long) {
        uploaded = maxOf(uploaded, version)
        save()
    }

    /** Another device's file, as just read from Drive ([me]: this device, whose own file is ignored). */
    @Synchronized
    fun replace(file: Plays.File, me: String) {
        if (file.device == me) return
        others = others + (file.device to file.songs)
        changed()
    }

    /** Forgets the other devices' counts and that anything was uploaded (sync turned off). */
    @Synchronized
    fun forgetDrive() {
        others = emptyMap()
        uploaded = 0
        changed()
    }

    private fun changed() {
        save()
        _state.value = PlayCountsState(mine, others)
    }

    private fun load() {
        try {
            val o = JsonFiles.read(file)?.jsonObject ?: return
            mine = Plays.decodeStats(o["mine"])
            others = (o["others"] as? JsonArray).orEmpty().mapNotNull { runCatching { Plays.decodeFile(it) }.getOrNull() }
                .associate { it.device to it.songs }
            version = (o["version"] as? JsonPrimitive)?.longOrNull ?: 0
            uploaded = (o["uploaded"] as? JsonPrimitive)?.longOrNull ?: 0
        } catch (_: Exception) {
            // A damaged cache: own counts restart; the others come back with the next sync.
        }
        _state.value = PlayCountsState(mine, others)
    }

    private fun save() {
        JsonFiles.write(
            file,
            JsonObject(
                linkedMapOf(
                    "format" to JsonPrimitive(FORMAT_VERSION),
                    "version" to JsonPrimitive(version),
                    "uploaded" to JsonPrimitive(uploaded),
                    "mine" to Plays.encodeStats(mine),
                    "others" to JsonArray(others.map { (d, songs) -> Plays.encodeFile(Plays.File(d, songs)) }),
                ),
            ),
        )
    }
}
