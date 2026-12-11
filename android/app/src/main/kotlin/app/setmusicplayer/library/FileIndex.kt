package app.setmusicplayer.library

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.data.JsonFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File

/** One audio file as the media scanner reports it. */
data class ScannedFile(
    /** MediaStore content URI on Android. */
    val key: String,
    val name: String,
    val size: Long,
    val mtime: Long,
    val addedAt: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
)

enum class FileOwner(val json: String) {
    /** The user's own file: the app never deletes it. */
    USER("user"),

    /** A copy the app made (downloaded from Drive): removed when its song is unmarked. */
    APP("app"),
}

data class FileEntry(
    val key: String,
    val name: String,
    val size: Long,
    val mtime: Long,
    val addedAt: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    /** Null until fingerprinted. */
    val songId: String?,
    val owner: FileOwner,
)

/**
 * `files/index.json` (FORMAT §7.2): local files ↔ songIds, and the fingerprint
 * cache. Thread-safe; [entries] publishes immutable snapshots.
 */
class FileIndex(private val file: File) {
    private val map = LinkedHashMap<String, FileEntry>()
    private val _entries = MutableStateFlow<List<FileEntry>>(emptyList())
    val entries: StateFlow<List<FileEntry>> = _entries.asStateFlow()

    @Synchronized
    fun load() {
        map.clear()
        try {
            JsonFiles.read(file)?.jsonObject?.get("files")?.jsonObject?.forEach { (key, value) ->
                val o = value.jsonObject
                fun s(k: String) = o.getValue(k).jsonPrimitive.content
                fun l(k: String) = o.getValue(k).jsonPrimitive.long
                map[key] = FileEntry(
                    key = key,
                    name = s("name"),
                    size = l("size"),
                    mtime = l("mtime"),
                    addedAt = l("addedAt"),
                    title = s("title"),
                    artist = s("artist"),
                    durationMs = l("durationMs"),
                    songId = o["songId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
                    owner = if (s("owner") == FileOwner.APP.json) FileOwner.APP else FileOwner.USER,
                )
            }
        } catch (_: Exception) {
            map.clear() // a damaged cache only costs re-fingerprinting
        }
        publish()
    }

    /**
     * Updates the index from a full scan. Unchanged files (same size and mtime)
     * keep their fingerprint; new or changed ones need one. Returns the entries
     * still waiting for a fingerprint.
     */
    @Synchronized
    fun applyScan(scanned: List<ScannedFile>): List<FileEntry> {
        val seen = HashSet<String>()
        for (s in scanned) {
            seen.add(s.key)
            val prev = map[s.key]
            val unchanged = prev != null && prev.size == s.size && prev.mtime == s.mtime
            map[s.key] = FileEntry(
                key = s.key,
                name = s.name,
                size = s.size,
                mtime = s.mtime,
                addedAt = s.addedAt,
                title = s.title,
                artist = s.artist,
                durationMs = s.durationMs,
                songId = if (unchanged) prev.songId else null,
                owner = prev?.owner ?: FileOwner.USER,
            )
        }
        map.keys.retainAll(seen)
        publish()
        return map.values.filter { it.songId == null }
    }

    @Synchronized
    fun setSongId(key: String, songId: String) {
        val entry = map[key] ?: return
        map[key] = entry.copy(songId = songId)
    }

    /** Records a copy the app wrote itself (downloaded from Drive). */
    @Synchronized
    fun addAppFile(file: ScannedFile, songId: String) {
        map[file.key] = FileEntry(
            file.key, file.name, file.size, file.mtime, file.addedAt, file.title, file.artist, file.durationMs,
            songId, FileOwner.APP,
        )
        publish()
        save()
    }

    @Synchronized
    fun remove(key: String) {
        if (map.remove(key) != null) {
            publish()
            save()
        }
    }

    @Synchronized
    fun publish() {
        _entries.value = map.values.toList()
    }

    @Synchronized
    fun save() {
        val files = map.mapValues { (_, e) ->
            JsonObject(
                mapOf(
                    "name" to JsonPrimitive(e.name),
                    "size" to JsonPrimitive(e.size),
                    "mtime" to JsonPrimitive(e.mtime),
                    "addedAt" to JsonPrimitive(e.addedAt),
                    "title" to JsonPrimitive(e.title),
                    "artist" to JsonPrimitive(e.artist),
                    "durationMs" to JsonPrimitive(e.durationMs),
                    "songId" to (e.songId?.let(::JsonPrimitive) ?: JsonNull),
                    "owner" to JsonPrimitive(e.owner.json),
                ),
            )
        }
        JsonFiles.write(file, JsonObject(mapOf("format" to JsonPrimitive(FORMAT_VERSION), "files" to JsonObject(files))))
    }
}
