package app.setmusicplayer.data.drive

import app.setmusicplayer.sync.ChangePage
import app.setmusicplayer.sync.Drive
import app.setmusicplayer.sync.RemoteChange
import app.setmusicplayer.sync.RemoteFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** Gives Drive access tokens (Google sign-in on Android). */
interface TokenSource {
    /** A valid access token. Throws [SignInRequiredException] if the user must sign in again. */
    suspend fun token(): String

    /** Drops a token Drive refused, so the next [token] call gets a fresh one. */
    suspend fun invalidate(token: String)
}

class SignInRequiredException : IOException("Google sign-in required")

/** Drive answered with an error status. */
class DriveHttpException(val code: Int, message: String) : IOException("Drive $code: $message")

/**
 * [Drive] over the Drive v3 REST API with the platform HTTP client: no extra
 * libraries, streamed transfers, nothing held in memory but small JSON files.
 */
class DriveRest(private val tokens: TokenSource) : Drive {
    override suspend fun find(parentId: String?, name: String): RemoteFile? =
        query("'${parentId ?: "root"}' in parents and name = '${escape(name)}' and trashed = false").firstOrNull()

    override suspend fun list(parentId: String): List<RemoteFile> = query("'$parentId' in parents and trashed = false")

    private suspend fun query(q: String): List<RemoteFile> {
        val out = ArrayList<RemoteFile>()
        var page: String? = null
        do {
            val url = "$API/files?pageSize=1000&spaces=drive&fields=nextPageToken,files($FILE_FIELDS)&q=${enc(q)}" +
                (page?.let { "&pageToken=${enc(it)}" } ?: "")
            val o = json(request("GET", url))
            o["files"]?.jsonArray?.forEach { out += file(it.jsonObject) }
            page = o.string("nextPageToken")
        } while (page != null)
        return out
    }

    override suspend fun createFolder(parentId: String?, name: String): RemoteFile {
        val meta = metadata(name, parentId ?: "root", mimeType = FOLDER)
        return file(json(request("POST", "$API/files?fields=$FILE_FIELDS", body = meta.toByteArray(), contentType = JSON)))
    }

    override suspend fun createJson(parentId: String, name: String, json: String): RemoteFile {
        val boundary = "smp${System.nanoTime()}"
        val body = buildString {
            append("--$boundary\r\nContent-Type: $JSON\r\n\r\n").append(metadata(name, parentId, mimeType = JSON)).append("\r\n")
            append("--$boundary\r\nContent-Type: $JSON\r\n\r\n").append(json).append("\r\n--$boundary--\r\n")
        }.toByteArray()
        val url = "$UPLOAD/files?uploadType=multipart&fields=$FILE_FIELDS"
        return file(json(request("POST", url, body = body, contentType = "multipart/related; boundary=$boundary")))
    }

    override suspend fun updateJson(fileId: String, json: String) {
        // HttpURLConnection has no PATCH; Google APIs accept the override header.
        request("POST", "$UPLOAD/files/$fileId?uploadType=media&fields=id", body = json.toByteArray(), contentType = JSON, patch = true)
    }

    override suspend fun readJson(fileId: String): String = request("GET", "$API/files/$fileId?alt=media")

    override suspend fun upload(
        parentId: String,
        name: String,
        mimeType: String,
        songId: String,
        length: Long,
        open: () -> InputStream,
    ): RemoteFile = withContext(Dispatchers.IO) {
        // Resumable upload: one request for the metadata, one streamed PUT for the bytes.
        val meta = metadata(name, parentId, mimeType, songId).toByteArray()
        val session = connect("POST", "$UPLOAD/files?uploadType=resumable&fields=$FILE_FIELDS").apply {
            setRequestProperty("Content-Type", JSON)
            setRequestProperty("X-Upload-Content-Type", mimeType)
            setRequestProperty("X-Upload-Content-Length", length.toString())
            doOutput = true
            setFixedLengthStreamingMode(meta.size)
            outputStream.use { it.write(meta) }
        }
        val location = try {
            check(session)
            session.getHeaderField("Location") ?: throw IOException("no upload location")
        } finally {
            session.disconnect()
        }
        val put = (URL(location).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Content-Type", mimeType)
            doOutput = true
            setFixedLengthStreamingMode(length)
        }
        try {
            open().use { input -> put.outputStream.use { input.copyTo(it, BUFFER) } }
            check(put)
            file(Json.parseToJsonElement(put.inputStream.use { it.readBytes().decodeToString() }).jsonObject)
        } finally {
            put.disconnect()
        }
    }

    override suspend fun download(fileId: String, sink: suspend (InputStream) -> Unit) {
        val c = withContext(Dispatchers.IO) { connect("GET", "$API/files/$fileId?alt=media").also(::check) }
        try {
            withContext(Dispatchers.IO) { c.inputStream.use { sink(it) } }
        } finally {
            c.disconnect()
        }
    }

    override suspend fun delete(fileId: String) {
        try {
            request("DELETE", "$API/files/$fileId")
        } catch (e: DriveHttpException) {
            if (e.code != 404) throw e // already gone: fine
        }
    }

    override suspend fun startPageToken(): String =
        json(request("GET", "$API/changes/startPageToken")).string("startPageToken") ?: throw IOException("no start page token")

    override suspend fun changes(pageToken: String): ChangePage {
        val fields = "nextPageToken,newStartPageToken,changes(fileId,removed,file($FILE_FIELDS))"
        val o = json(request("GET", "$API/changes?pageSize=1000&spaces=drive&fields=${enc(fields)}&pageToken=${enc(pageToken)}"))
        val changes = o["changes"]?.jsonArray.orEmpty().map { e ->
            val c = e.jsonObject
            RemoteChange(
                fileId = c.string("fileId") ?: "",
                removed = c["removed"]?.jsonPrimitive?.booleanOrNull ?: false,
                file = (c["file"] as? JsonObject)?.let(::file),
            )
        }
        return ChangePage(changes, o.string("nextPageToken"), o.string("newStartPageToken"))
    }

    // --- HTTP --------------------------------------------------------------------------------------

    private var token: String? = null

    private suspend fun connect(method: String, url: String): HttpURLConnection {
        val t = token ?: tokens.token().also { token = it }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $t")
        }
    }

    /** A small request whose answer is text; retried once with a fresh token after a 401. */
    private suspend fun request(
        method: String,
        url: String,
        body: ByteArray? = null,
        contentType: String? = null,
        patch: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val c = connect(method, url)
            try {
                if (patch) c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                if (body != null) {
                    c.doOutput = true
                    contentType?.let { c.setRequestProperty("Content-Type", it) }
                    c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use { it.write(body) }
                }
                if (c.responseCode == 401 && attempt == 0) {
                    token?.let { tokens.invalidate(it) }
                    token = null
                    continue
                }
                check(c)
                return@withContext c.inputStream.use { it.readBytes().decodeToString() }
            } finally {
                c.disconnect()
            }
        }
        throw SignInRequiredException()
    }

    private fun check(c: HttpURLConnection) {
        val code = c.responseCode
        if (code !in 200..299) {
            val detail = c.errorStream?.use { it.readBytes().decodeToString().take(300) }.orEmpty()
            throw DriveHttpException(code, detail)
        }
    }

    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        private const val FOLDER = "application/vnd.google-apps.folder"
        private const val JSON = "application/json; charset=UTF-8"
        private const val FILE_FIELDS = "id,name,parents,appProperties,createdTime,trashed"
        private const val TIMEOUT_MS = 60_000
        private const val BUFFER = 64 * 1024

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        /** Escapes a value inside a Drive query string literal. */
        fun escape(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

        fun metadata(name: String, parentId: String, mimeType: String? = null, songId: String? = null): String =
            JsonObject(
                buildMap {
                    put("name", JsonPrimitive(name))
                    put("parents", JsonArray(listOf(JsonPrimitive(parentId))))
                    mimeType?.let { put("mimeType", JsonPrimitive(it.substringBefore(';'))) }
                    songId?.let { put("appProperties", JsonObject(mapOf("songId" to JsonPrimitive(it)))) }
                },
            ).toString()

        fun file(o: JsonObject) = RemoteFile(
            id = o.string("id") ?: throw IOException("file without id"),
            name = o.string("name").orEmpty(),
            parents = (o["parents"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
            songId = (o["appProperties"] as? JsonObject)?.string("songId"),
            createdTime = o.string("createdTime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0,
            trashed = o["trashed"]?.jsonPrimitive?.booleanOrNull ?: false,
        )

        private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

        private fun JsonObject.string(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
