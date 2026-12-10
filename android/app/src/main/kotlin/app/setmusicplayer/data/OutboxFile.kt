package app.setmusicplayer.data

import app.setmusicplayer.core.Codec
import app.setmusicplayer.core.Op
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * `library/outbox.jsonl`: ops applied locally but not yet uploaded (SYNC §1).
 * Appending + fsync is the point of durability for every user action.
 */
class OutboxFile(private val file: File) {
    fun append(ops: List<Op>) {
        if (ops.isEmpty()) return
        file.parentFile?.mkdirs()
        val text = ops.joinToString("") { Codec.encodeOp(it).toString() + "\n" }
        FileOutputStream(file, true).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    /** All ops. A torn last line (crash during append) is ignored. */
    fun readAll(): List<Op> {
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.mapNotNull { line ->
            try {
                Codec.decodeOp(Json.parseToJsonElement(line))
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Removes the first [count] ops (after they were uploaded). */
    fun removeFirst(count: Int) {
        val rest = readAll().drop(count)
        JsonFiles.writeAtomic(file, rest.joinToString("") { Codec.encodeOp(it).toString() + "\n" })
    }
}
