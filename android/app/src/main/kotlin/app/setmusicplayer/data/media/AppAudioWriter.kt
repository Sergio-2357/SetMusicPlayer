package app.setmusicplayer.data.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.setmusicplayer.core.Candidates
import app.setmusicplayer.library.ScannedFile
import app.setmusicplayer.sync.LocalAudio
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Songs downloaded from Drive go to Music/SetMusicPlayer/ through MediaStore (no storage permission needed). */
class AppAudioWriter(private val context: Context) : LocalAudio {
    private val resolver get() = context.contentResolver

    /** The collection the scanner uses, so keys match (MediaStoreSource). */
    private val collection: Uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    override fun open(key: String): InputStream =
        resolver.openInputStream(Uri.parse(key)) ?: throw FileNotFoundException(key)

    override fun write(fileName: String, write: (OutputStream) -> Unit): ScannedFile {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/SetMusicPlayer/")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val inserted = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("could not create $fileName")
        try {
            (resolver.openOutputStream(inserted) ?: throw IOException("could not write $fileName")).use(write)
            resolver.update(inserted, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(inserted, null, null)
            throw if (e is IOException) e else IOException(e)
        }
        val key = ContentUris.withAppendedId(collection, ContentUris.parseId(inserted))
        return describe(key, fileName)
    }

    override fun delete(key: String) {
        resolver.delete(Uri.parse(key), null, null)
    }

    /** Reads back what MediaStore recorded, so the next scan sees the file as unchanged. */
    private fun describe(key: Uri, fileName: String): ScannedFile {
        val columns = arrayOf(
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
        )
        resolver.query(key, columns, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                return ScannedFile(
                    key = key.toString(),
                    name = fileName,
                    size = c.getLong(0),
                    mtime = c.getLong(1),
                    addedAt = c.getLong(2),
                    title = c.getString(3).orEmpty().ifBlank { Candidates.titleFromFileName(fileName) },
                    artist = c.getString(4).orEmpty().takeUnless { it == MediaStore.UNKNOWN_STRING }.orEmpty(),
                    durationMs = c.getLong(5),
                )
            }
        }
        throw IOException("$fileName vanished after writing")
    }
}
