package app.setmusicplayer.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import app.setmusicplayer.data.media.CoverReader
import java.io.File
import java.util.concurrent.Executors

/**
 * Song covers, read from the picture embedded in each song's own file (PLAN §8).
 *
 * Light on battery: a cover is read only when a screen asks for it, once per song
 * ever. It is then kept as a small JPEG in [dir] (`<songId>.jpg`; an empty file
 * means "no cover"), and as decoded bitmaps in a small memory cache. A cached file
 * older than the song's file (tags edited) is read again.
 *
 * [load] is called on the main thread; the work runs on one background thread.
 */
class Covers(
    private val dir: File,
    private val files: FileIndex,
    private val reader: CoverReader,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "covers")
    }
    private val memory = object : LruCache<String, Bitmap>(MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Songs known to have no cover (main thread only). */
    private val none = HashSet<String>()

    /** Requests in progress → who is waiting (main thread only). */
    private val waiting = HashMap<String, MutableList<(Bitmap?) -> Unit>>()

    private var indexed: List<FileEntry>? = null
    private var bySong: Map<String, FileEntry> = emptyMap()

    /**
     * Calls [onLoaded] with the cover of [songId], scaled for a [sizePx] square, or
     * null if the song has none. Answers at once when it is in memory.
     */
    fun load(songId: String, sizePx: Int, onLoaded: (Bitmap?) -> Unit) {
        val key = "$songId@$sizePx"
        memory.get(key)?.let { return onLoaded(it) }
        if (songId in none) return onLoaded(null)
        waiting[key]?.let { it += onLoaded; return }
        waiting[key] = mutableListOf(onLoaded)
        worker.execute {
            val result = runCatching { produce(songId, sizePx) }.getOrDefault(Result.Unknown)
            main.post { deliver(songId, key, result) }
        }
    }

    private fun deliver(songId: String, key: String, result: Result) {
        val bitmap = (result as? Result.Cover)?.bitmap
        if (bitmap != null) memory.put(key, bitmap)
        if (result == Result.NoCover) none += songId
        waiting.remove(key)?.forEach { it(bitmap) }
    }

    private sealed interface Result {
        class Cover(val bitmap: Bitmap) : Result

        data object NoCover : Result

        /** No local file to read yet (e.g. still downloading): ask again later. */
        data object Unknown : Result
    }

    /** Worker thread. */
    private fun produce(songId: String, sizePx: Int): Result {
        val entry = entryFor(songId)
        val cached = File(dir, "$songId.jpg")
        val fresh = cached.exists() && (entry == null || cached.lastModified() >= entry.mtime * 1000)
        if (!fresh) {
            if (entry == null) return Result.Unknown
            dir.mkdirs()
            val tmp = File(dir, "$songId.tmp")
            tmp.writeBytes(reader.read(entry.key)?.let(::shrink) ?: ByteArray(0))
            tmp.renameTo(cached)
        }
        if (cached.length() == 0L) return Result.NoCover
        val bitmap = decode(cached, sizePx) ?: return Result.NoCover
        return Result.Cover(bitmap)
    }

    @Synchronized
    private fun entryFor(songId: String): FileEntry? {
        val entries = files.entries.value
        if (entries !== indexed) {
            indexed = entries
            bySong = entries.filter { it.songId != null }.associateBy { it.songId!! }
        }
        return bySong[songId]
    }

    companion object {
        /** Largest side of a stored cover: enough for the Now playing screen. */
        const val STORED_PX = 600
        private const val MEMORY_BYTES = 6 * 1024 * 1024

        /** Re-encodes an embedded picture as a JPEG at most [STORED_PX] wide or high; null if unreadable. */
        fun shrink(image: ByteArray): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, STORED_PX) }
            val decoded = BitmapFactory.decodeByteArray(image, 0, image.size, options) ?: return null
            val scale = STORED_PX.toFloat() / maxOf(decoded.width, decoded.height)
            val sized = if (scale < 1f) {
                Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true)
            } else {
                decoded
            }
            return java.io.ByteArrayOutputStream().use { out ->
                sized.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.toByteArray()
            }
        }

        private fun decode(file: File, sizePx: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0) return null
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, sizePx) }
            return BitmapFactory.decodeFile(file.path, options)
        }

        /** The largest power of two that keeps the smaller side at least [target]. */
        private fun sampleSize(width: Int, height: Int, target: Int): Int {
            var sample = 1
            while (minOf(width, height) / (sample * 2) >= target) sample *= 2
            return sample
        }
    }
}
