package app.setmusicplayer.data

import app.setmusicplayer.core.FORMAT_VERSION
import app.setmusicplayer.core.Ids
import app.setmusicplayer.core.RandomSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File

/** `device.json` (FORMAT §7): this device's identity and counters. */
data class DeviceInfo(
    val deviceId: String,
    val name: String,
    val lastHlc: String?,
    val nextSeq: Long,
) {
    fun toJson(): JsonObject = JsonObject(
        buildMap {
            put("format", JsonPrimitive(FORMAT_VERSION))
            put("deviceId", JsonPrimitive(deviceId))
            put("name", JsonPrimitive(name))
            lastHlc?.let { put("lastHlc", JsonPrimitive(it)) }
            put("nextSeq", JsonPrimitive(nextSeq))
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
                    nextSeq = o.getValue("nextSeq").jsonPrimitive.long,
                )
            }
            val created = DeviceInfo(Ids.newDeviceId(rng), defaultName, null, 1)
            JsonFiles.write(file, created.toJson())
            return created
        }
    }
}
