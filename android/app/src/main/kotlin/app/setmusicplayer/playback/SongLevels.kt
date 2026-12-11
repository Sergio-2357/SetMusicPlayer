package app.setmusicplayer.playback

import android.os.Handler
import android.os.Looper
import android.os.Process
import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.data.JsonFiles
import app.setmusicplayer.data.media.LevelReader
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.Executors

/**
 * Each song's measured [Levels], kept in `levels.json` (FORMAT §7) so a song is
 * read only once. Measuring runs on one low-priority thread; answers come on the
 * main thread. Main thread only.
 */
class SongLevels(private val file: File, private val reader: LevelReader) : LevelSource {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "song-levels").apply { isDaemon = true }
    }
    private val known: MutableMap<String, Levels> = load()

    /** Songs that could not be read this session (not saved: the file may come back). */
    private val unreadable = HashSet<String>()

    /** Songs being measured → who is waiting. */
    private val waiting = HashMap<String, MutableList<(Levels?) -> Unit>>()

    override fun known(songId: String): Levels? = known[songId]

    override fun measure(track: Track, done: (Levels?) -> Unit) {
        known[track.songId]?.let { return done(it) }
        if (track.songId in unreadable) return done(null)
        // Answer within MAX_WAIT_MS whatever happens; a later result is still kept.
        var answered = false
        val answer = { levels: Levels? ->
            if (!answered) {
                answered = true
                done(levels)
            }
        }
        main.postDelayed({ answer(null) }, MAX_WAIT_MS)
        waiting[track.songId]?.let { it += answer; return }
        waiting[track.songId] = mutableListOf(answer)
        worker.execute {
            val levels = runCatching { reader.read(track.uri) }.getOrNull()
            main.post { finish(track.songId, levels) }
        }
    }

    private fun finish(songId: String, levels: Levels?) {
        if (levels != null) {
            known[songId] = levels
            save()
        } else {
            unreadable += songId
        }
        waiting.remove(songId)?.forEach { it(levels) }
    }

    private fun load(): MutableMap<String, Levels> = try {
        val songs = JsonFiles.read(file)?.jsonObject?.get("songs")?.jsonObject ?: JsonObject(emptyMap())
        songs.mapNotNull { (id, value) ->
            val o = value as? JsonObject ?: return@mapNotNull null
            val peak = o["peak"]?.jsonPrimitive?.floatOrNull ?: return@mapNotNull null
            id to Levels(peak, o["loudness"]?.jsonPrimitive?.doubleOrNull)
        }.toMap(HashMap())
    } catch (_: Exception) {
        HashMap()
    }

    private fun save() {
        val songs = known.mapValues { (_, l) ->
            JsonObject(listOfNotNull("peak" to JsonPrimitive(l.peak), l.loudness?.let { "loudness" to JsonPrimitive(it) }).toMap())
        }
        JsonFiles.write(file, JsonObject(mapOf("format" to JsonPrimitive(FORMAT_VERSION), "songs" to JsonObject(songs))))
    }

    companion object {
        /** Playback waits this long at most for a song to be measured (SEMANTICS §14). */
        const val MAX_WAIT_MS = 3_000L
    }
}
