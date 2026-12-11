package app.setmusicplayer.data.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

/** Reads the picture embedded in an audio file's tags (e.g. ID3 APIC, FLAC PICTURE, MP4 covr). */
fun interface CoverReader {
    /** The encoded image (JPEG/PNG) of the file at [key] (FileIndex key), or null if it has none. */
    fun read(key: String): ByteArray?
}

/** [CoverReader] over Android's MediaMetadataRetriever. */
class RetrieverCoverReader(context: Context) : CoverReader {
    private val context = context.applicationContext

    override fun read(key: String): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(key))
            retriever.embeddedPicture
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
