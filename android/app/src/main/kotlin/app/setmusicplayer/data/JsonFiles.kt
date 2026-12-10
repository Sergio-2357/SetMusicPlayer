package app.setmusicplayer.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.FileOutputStream

/** Small helpers for the device-local JSON files (FORMAT §7). */
object JsonFiles {
    /** Write-to-temp, fsync, rename: a crash never leaves a half-written file. */
    fun writeAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "cannot replace $file" }
        }
    }

    fun write(file: File, json: JsonElement) = writeAtomic(file, json.toString())

    /** The parsed file, or null if it does not exist. Throws if it is corrupt. */
    fun read(file: File): JsonElement? =
        if (file.exists()) Json.parseToJsonElement(file.readText(Charsets.UTF_8)) else null
}
