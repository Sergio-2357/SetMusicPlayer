package app.setmusicplayer.data

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.core.PlayMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** `settings.json` (FORMAT §7): per-device preferences, never synced. */
data class Settings(
    val playMode: PlayMode = PlayMode.IN_ORDER,
    val lastTimerMinutes: Int = 30,
    /** The user signed in to Google Drive on this phone. */
    val syncEnabled: Boolean = false,
    /** When the last sync finished successfully (ms), or 0. */
    val lastSyncAt: Long = 0,
) {
    fun toJson() = JsonObject(
        mapOf(
            "format" to JsonPrimitive(FORMAT_VERSION),
            "playMode" to JsonPrimitive(playMode.json),
            "lastTimerMinutes" to JsonPrimitive(lastTimerMinutes),
            "syncEnabled" to JsonPrimitive(syncEnabled),
            "lastSyncAt" to JsonPrimitive(lastSyncAt),
        ),
    )

    companion object {
        fun fromJson(o: JsonObject) = Settings(
            playMode = o["playMode"]?.jsonPrimitive?.content?.let { runCatching { PlayMode.fromJson(it) }.getOrNull() } ?: PlayMode.IN_ORDER,
            lastTimerMinutes = o["lastTimerMinutes"]?.jsonPrimitive?.int?.takeIf { it >= 1 } ?: 30,
            syncEnabled = o["syncEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
            lastSyncAt = o["lastSyncAt"]?.jsonPrimitive?.longOrNull ?: 0,
        )
    }
}

/** Loads settings once and writes them on every change (a few bytes, rarely). */
class SettingsFile(private val file: File) {
    @Volatile
    var value: Settings = try {
        JsonFiles.read(file)?.jsonObject?.let(Settings::fromJson) ?: Settings()
    } catch (_: Exception) {
        Settings()
    }
        private set

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(value)
        if (next == value) return
        value = next
        JsonFiles.write(file, next.toJson())
    }
}
