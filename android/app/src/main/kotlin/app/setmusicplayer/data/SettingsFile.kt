package app.setmusicplayer.data

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.Plays
import app.setmusicplayer.playback.Normalization
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * The song played last and where it came from, so the home-screen widget can show
 * it and its Play button can resume it after the app was closed (docs/UI.md §5).
 * [list] is a playlist id (or `all` / `new`); otherwise [expr] is a combination that
 * was played without saving it, as FORMAT §4.1 JSON text.
 */
data class LastPlayed(
    val songId: String,
    val title: String,
    val artist: String,
    val list: String?,
    val expr: String?,
    val positionMs: Long,
) {
    fun toJson() = JsonObject(
        buildMap {
            put("songId", JsonPrimitive(songId))
            put("title", JsonPrimitive(title))
            put("artist", JsonPrimitive(artist))
            list?.let { put("list", JsonPrimitive(it)) }
            expr?.let { put("expr", JsonPrimitive(it)) }
            put("positionMs", JsonPrimitive(positionMs))
        },
    )

    companion object {
        fun fromJson(o: JsonObject): LastPlayed? {
            fun text(key: String) = o[key]?.jsonPrimitive?.contentOrNull
            return LastPlayed(
                songId = text("songId") ?: return null,
                title = text("title").orEmpty(),
                artist = text("artist").orEmpty(),
                list = text("list"),
                expr = text("expr"),
                positionMs = o["positionMs"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0) ?: 0,
            ).takeIf { it.list != null || it.expr != null }
        }
    }
}

/** `settings.json` (FORMAT §7): per-device preferences, never synced. */
data class Settings(
    val playMode: PlayMode = PlayMode.IN_ORDER,
    val lastTimerMinutes: Int = 30,
    /** The user signed in to Google Drive on this phone. */
    val syncEnabled: Boolean = false,
    /** When the last sync finished successfully (ms), or 0. */
    val lastSyncAt: Long = 0,
    /** The app volume slider, in percent (SEMANTICS §13). */
    val appVolume: Int = 100,
    /** "Volume up to 200%": the slider goes to 200 instead of 100. */
    val volumeBoost: Boolean = false,
    /** "Volume slider": the player shows the app volume slider and uses it. */
    val volumeSlider: Boolean = false,
    /** Volume normalization (SEMANTICS §14). */
    val normalization: Normalization = Normalization.OFF,
    /** The playlist order's k (SEMANTICS §15): a playlist's total is divided by |p|^(1/k). */
    val playlistSizeRoot: Double = Plays.DEFAULT_SIZE_ROOT,
    /** For the home-screen widget; null until something has played. */
    val lastPlayed: LastPlayed? = null,
) {
    fun toJson() = JsonObject(
        listOfNotNull(
            "format" to JsonPrimitive(FORMAT_VERSION),
            "playMode" to JsonPrimitive(playMode.json),
            "lastTimerMinutes" to JsonPrimitive(lastTimerMinutes),
            "syncEnabled" to JsonPrimitive(syncEnabled),
            "lastSyncAt" to JsonPrimitive(lastSyncAt),
            "appVolume" to JsonPrimitive(appVolume),
            "volumeBoost" to JsonPrimitive(volumeBoost),
            "volumeSlider" to JsonPrimitive(volumeSlider),
            "normalization" to JsonPrimitive(normalization.json),
            "playlistSizeRoot" to JsonPrimitive(playlistSizeRoot),
            lastPlayed?.let { "lastPlayed" to it.toJson() },
        ).toMap(),
    )

    companion object {
        fun fromJson(o: JsonObject) = Settings(
            playMode = o["playMode"]?.jsonPrimitive?.content?.let { runCatching { PlayMode.fromJson(it) }.getOrNull() } ?: PlayMode.IN_ORDER,
            lastTimerMinutes = o["lastTimerMinutes"]?.jsonPrimitive?.int?.takeIf { it >= 1 } ?: 30,
            syncEnabled = o["syncEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
            lastSyncAt = o["lastSyncAt"]?.jsonPrimitive?.longOrNull ?: 0,
            volumeBoost = o["volumeBoost"]?.jsonPrimitive?.booleanOrNull ?: false,
            appVolume = (o["appVolume"]?.jsonPrimitive?.intOrNull ?: 100)
                .coerceIn(0, if (o["volumeBoost"]?.jsonPrimitive?.booleanOrNull == true) 200 else 100),
            volumeSlider = o["volumeSlider"]?.jsonPrimitive?.booleanOrNull ?: false,
            normalization = Normalization.fromJson(o["normalization"]?.jsonPrimitive?.contentOrNull),
            playlistSizeRoot = (o["playlistSizeRoot"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                ?.takeIf { it.isFinite() }?.let(Plays::clampSizeRoot) ?: Plays.DEFAULT_SIZE_ROOT,
            lastPlayed = (o["lastPlayed"] as? JsonObject)?.let(LastPlayed::fromJson),
        )
    }
}

/** Loads settings once and writes them on every change (a few bytes, rarely). */
class SettingsFile(private val file: File) {
    private val _flow = MutableStateFlow(
        try {
            JsonFiles.read(file)?.jsonObject?.let(Settings::fromJson) ?: Settings()
        } catch (_: Exception) {
            Settings()
        },
    )

    /** The settings, for whoever needs to follow changes. */
    val flow: StateFlow<Settings> = _flow

    val value: Settings get() = _flow.value

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(value)
        if (next == value) return
        JsonFiles.write(file, next.toJson())
        _flow.value = next
    }
}
