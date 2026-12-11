package app.setmusicplayer.sync

import java.io.InputStream

/** A file or folder on Drive, as far as sync cares. */
data class RemoteFile(
    val id: String,
    val name: String,
    val parents: List<String> = emptyList(),
    /** `appProperties.songId` of an audio file in `songs/`. */
    val songId: String? = null,
    /** Milliseconds since the epoch. */
    val createdTime: Long = 0,
    val trashed: Boolean = false,
)

/** One entry of Drive's change feed. [file] is null when the file is gone. */
data class RemoteChange(val fileId: String, val removed: Boolean, val file: RemoteFile?)

data class ChangePage(val changes: List<RemoteChange>, val nextPageToken: String?, val newStartPageToken: String?)

/**
 * The sync engine's port to Google Drive (implemented over REST by [DriveRest],
 * in memory by the tests). `parentId = null` means the root of My Drive.
 * Every call may throw [java.io.IOException]; the sync then stops and is retried.
 */
interface Drive {
    suspend fun find(parentId: String?, name: String): RemoteFile?

    /** Every (non-trashed) child of a folder. */
    suspend fun list(parentId: String): List<RemoteFile>

    suspend fun createFolder(parentId: String?, name: String): RemoteFile

    suspend fun createJson(parentId: String, name: String, json: String): RemoteFile

    suspend fun updateJson(fileId: String, json: String)

    suspend fun readJson(fileId: String): String

    /** Streams an audio file of [length] bytes up; [open] is called once and its stream closed by the callee. */
    suspend fun upload(parentId: String, name: String, mimeType: String, songId: String, length: Long, open: () -> InputStream): RemoteFile

    /** Streams a file down into [sink]. */
    suspend fun download(fileId: String, sink: suspend (InputStream) -> Unit)

    suspend fun delete(fileId: String)

    suspend fun startPageToken(): String

    suspend fun changes(pageToken: String): ChangePage
}
