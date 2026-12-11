package app.setmusicplayer.sync

import app.setmusicplayer.core.LibraryView
import app.setmusicplayer.core.SongMeta
import app.setmusicplayer.library.FileEntry
import app.setmusicplayer.library.FileIndex
import app.setmusicplayer.library.FileOwner
import app.setmusicplayer.library.ScannedFile
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

/** The phone's audio storage as the audio sync needs it (MediaStore on Android). */
interface LocalAudio {
    fun open(key: String): InputStream

    /** Writes a new file into the app's music folder; returns it as the scanner will see it. */
    fun write(fileName: String, write: (OutputStream) -> Unit): ScannedFile

    fun delete(key: String)
}

/**
 * The audio step of a sync (SYNC §4): upload marked songs Drive lacks, download
 * marked songs this phone lacks (only after a complete scan, so an old copy on
 * the phone is reused instead of downloaded again), and clean up after unmarks.
 * One transfer at a time, streamed; a failed transfer is retried next sync.
 */
class AudioSync(
    private val drive: Drive,
    private val view: () -> LibraryView?,
    private val index: FileIndex,
    private val local: LocalAudio,
    /** Scans and waits for fingerprints; false if audio files can't be read. */
    private val scanBarrier: suspend () -> Boolean,
) : AudioTransfer {
    override suspend fun run(songsFolder: String, driveSongs: Map<String, String>): Map<String, String> {
        val canSeeFiles = scanBarrier()
        val library = view() ?: return driveSongs
        val onDrive = driveSongs.toMutableMap()
        var failure: IOException? = null
        suspend fun attempt(block: suspend () -> Unit) {
            coroutineContext.ensureActive()
            try {
                block()
            } catch (e: IOException) {
                failure = failure ?: e
            }
        }

        val files = index.entries.value.filter { it.songId != null }.groupBy { it.songId!! }
        for ((songId, entries) in files) {
            val song = library.songs[songId]
            val app = entries.filter { it.owner == FileOwner.APP }
            when {
                // Prefer the user's copy: the downloaded one is redundant.
                song?.marked == true && app.size < entries.size -> app.forEach { attempt { deleteLocal(it) } }
                // Unmarked: the app's copies go; the user's files stay (they become New again).
                song != null && !song.marked -> app.forEach { attempt { deleteLocal(it) } }
            }
        }

        for ((songId, song) in library.songs) {
            val meta = song.meta ?: continue
            val driveId = onDrive[songId]
            val mine = files[songId]?.sortedBy { if (it.owner == FileOwner.USER) 0 else 1 }?.firstOrNull()
            when {
                !song.marked && driveId != null -> attempt {
                    drive.delete(driveId)
                    onDrive.remove(songId)
                }
                song.marked && driveId == null && mine != null -> attempt {
                    val file = drive.upload(songsFolder, "$songId.${meta.ext}", mimeType(meta.ext), songId, mine.size) { local.open(mine.key) }
                    onDrive[songId] = file.id
                }
                song.marked && driveId != null && mine == null && canSeeFiles -> attempt { download(songId, meta, driveId) }
            }
        }
        failure?.let { throw it }
        return onDrive
    }

    private suspend fun download(songId: String, meta: SongMeta, driveId: String) {
        var written: ScannedFile? = null
        drive.download(driveId) { input ->
            written = local.write(fileName(meta)) { out -> input.copyTo(out, BUFFER) }
        }
        index.addAppFile(checkNotNull(written), songId)
    }

    private fun deleteLocal(entry: FileEntry) {
        local.delete(entry.key)
        index.remove(entry.key)
    }

    companion object {
        private const val BUFFER = 64 * 1024

        /** "Artist - Title.ext", safe for any file system. */
        fun fileName(meta: SongMeta): String {
            val base = listOf(meta.artist, meta.title).filter { it.isNotBlank() }.joinToString(" - ")
                .ifBlank { meta.originalName.substringBeforeLast('.') }
            val safe = base.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().take(120).ifBlank { "song" }
            return "$safe.${meta.ext}"
        }

        fun mimeType(ext: String): String = when (ext.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            else -> "application/octet-stream"
        }
    }
}
