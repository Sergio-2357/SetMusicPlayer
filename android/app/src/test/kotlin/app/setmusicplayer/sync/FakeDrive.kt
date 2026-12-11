package app.setmusicplayer.sync

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** Google Drive in memory, with a change feed. Shared by several test devices. */
class FakeDrive(private val clock: () -> Long = { 0 }) : Drive {
    class Entry(var file: RemoteFile, var bytes: ByteArray, val folder: Boolean)

    val entries = LinkedHashMap<String, Entry>()
    private val feed = mutableListOf<RemoteChange>()
    private var nextId = 1

    /** Set to make the next call of that name fail (after doing its work if [afterWork]). */
    var failNext: String? = null
    var afterWork = false

    private fun maybeFail(call: String, before: Boolean) {
        if (failNext == call && afterWork != before) {
            failNext = null
            throw IOException("fake failure in $call")
        }
    }

    private fun add(parentId: String?, name: String, bytes: ByteArray, folder: Boolean, songId: String? = null): RemoteFile {
        val f = RemoteFile("f${nextId++}", name, listOfNotNull(parentId ?: "root"), songId, clock())
        entries[f.id] = Entry(f, bytes, folder)
        feed += RemoteChange(f.id, false, f)
        return f
    }

    fun files(parentId: String) = entries.values.filter { !it.folder && parentId in it.file.parents }.map { it.file }

    fun text(fileId: String) = String(entries.getValue(fileId).bytes)

    override suspend fun find(parentId: String?, name: String) =
        entries.values.firstOrNull { (parentId ?: "root") in it.file.parents && it.file.name == name }?.file

    override suspend fun list(parentId: String) = entries.values.filter { parentId in it.file.parents }.map { it.file }

    override suspend fun createFolder(parentId: String?, name: String) = add(parentId, name, ByteArray(0), true)

    override suspend fun createJson(parentId: String, name: String, json: String): RemoteFile {
        maybeFail("createJson", before = true)
        return add(parentId, name, json.toByteArray(), false).also { maybeFail("createJson", before = false) }
    }

    override suspend fun updateJson(fileId: String, json: String) {
        val e = entries[fileId] ?: throw IOException("404")
        e.bytes = json.toByteArray()
        feed += RemoteChange(fileId, false, e.file)
    }

    override suspend fun readJson(fileId: String) = String(entries[fileId]?.bytes ?: throw IOException("404"))

    override suspend fun upload(parentId: String, name: String, mimeType: String, songId: String, length: Long, open: () -> InputStream): RemoteFile {
        maybeFail("upload", before = true)
        val bytes = open().use { it.readBytes() }
        return add(parentId, name, bytes, false, songId)
    }

    override suspend fun download(fileId: String, sink: suspend (InputStream) -> Unit) {
        val e = entries[fileId] ?: throw IOException("404")
        sink(ByteArrayInputStream(e.bytes))
    }

    override suspend fun delete(fileId: String) {
        entries.remove(fileId) ?: throw IOException("404")
        feed += RemoteChange(fileId, true, null)
    }

    override suspend fun startPageToken() = feed.size.toString()

    override suspend fun changes(pageToken: String): ChangePage {
        val from = pageToken.toInt()
        val page = feed.drop(from).take(PAGE)
        val end = from + page.size
        return if (end < feed.size) ChangePage(page, end.toString(), null) else ChangePage(page, null, end.toString())
    }

    companion object {
        const val PAGE = 3
    }
}
