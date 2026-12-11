package app.setmusicplayer.data

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.core.Ids
import app.setmusicplayer.core.RandomSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** `device.json` (FORMAT §7): this device's identity and its latest clock. */
data class DeviceInfo(
    val deviceId: String,
    val name: String,
    val lastHlc: String?,
) {
    fun toJson(): JsonObject = JsonObject(
        buildMap {
            put("format", JsonPrimitive(FORMAT_VERSION))
            put("deviceId", JsonPrimitive(deviceId))
            put("name", JsonPrimitive(name))
            lastHlc?.let { put("lastHlc", JsonPrimitive(it)) }
        },
    )

    companion object {
        /** Loads `device.json`, creating a new identity on first run. */
        fun loadOrCreate(file: File, defaultName: String, rng: RandomSource): DeviceInfo {
            JsonFiles.read(file)?.jsonObject?.let { o ->
                return DeviceInfo(
                    deviceId = o.getValue("deviceId").jsonPrimitive.content,
                    name = o.getValue("name").jsonPrimitive.content,
                    lastHlc = o["lastHlc"]?.jsonPrimitive?.content,
                )
            }
            val created = DeviceInfo(Ids.newDeviceId(rng), defaultName, null)
            JsonFiles.write(file, created.toJson())
            return created
        }
    }
}
