package app.setmusicplayer.data.media

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.setmusicplayer.core.ByteSource
import app.setmusicplayer.core.Candidates
import app.setmusicplayer.core.ChannelSource
import app.setmusicplayer.library.FileOpener
import app.setmusicplayer.library.MediaSource
import app.setmusicplayer.library.ScannedFile
import android.net.Uri
import java.io.FileInputStream
import java.io.FileNotFoundException

/** Permission needed to read other apps' audio files on this Android version. */
val audioPermission: String
    get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

fun hasAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED

/** Queries every audio file Android lets the app see, minus the excluded ones (SEMANTICS §10). */
class MediaStoreSource(private val context: Context) : MediaSource {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun query(): List<ScannedFile>? {
        if (!hasAudioPermission(context)) return null
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val columns = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_MODIFIED)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.RELATIVE_PATH)
            add(MediaStore.Audio.Media.IS_RINGTONE)
            add(MediaStore.Audio.Media.IS_NOTIFICATION)
            add(MediaStore.Audio.Media.IS_ALARM)
            if (Build.VERSION.SDK_INT >= 31) add(MediaStore.Audio.Media.IS_RECORDING)
        }.toTypedArray()
        val out = ArrayList<ScannedFile>()
        resolver.query(collection, columns, null, null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val name = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val size = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val modified = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val added = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val title = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val duration = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val path = c.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
            val flags = listOf(
                MediaStore.Audio.Media.IS_RINGTONE,
                MediaStore.Audio.Media.IS_NOTIFICATION,
                MediaStore.Audio.Media.IS_ALARM,
            ).map(c::getColumnIndexOrThrow) +
                if (Build.VERSION.SDK_INT >= 31) listOf(c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_RECORDING)) else emptyList()
            while (c.moveToNext()) {
                if (flags.any { c.getInt(it) != 0 }) continue
                if (Candidates.isExcludedAndroidPath(c.getString(path) ?: "")) continue
                val fileName = c.getString(name) ?: continue
                val artistName = c.getString(artist).orEmpty().takeUnless { it == MediaStore.UNKNOWN_STRING }.orEmpty()
                out.add(
                    ScannedFile(
                        key = ContentUris.withAppendedId(collection, c.getLong(id)).toString(),
                        name = fileName,
                        size = c.getLong(size),
                        mtime = c.getLong(modified),
                        addedAt = c.getLong(added),
                        title = c.getString(title).orEmpty().ifBlank { Candidates.titleFromFileName(fileName) },
                        artist = artistName,
                        durationMs = c.getLong(duration),
                    ),
                )
            }
        }
        return out
    }
}

/** Opens content URIs for fingerprinting. */
class ContentResolverOpener(private val context: Context) : FileOpener {
    override fun <T> open(key: String, block: (ByteSource) -> T): T {
        val pfd = context.contentResolver.openFileDescriptor(Uri.parse(key), "r")
            ?: throw FileNotFoundException(key)
        return pfd.use { FileInputStream(it.fileDescriptor).use { stream -> block(ChannelSource(stream.channel)) } }
    }
}
