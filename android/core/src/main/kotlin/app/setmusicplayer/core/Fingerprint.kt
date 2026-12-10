package app.setmusicplayer.core

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Random-access byte reader. Implementations: [BytesSource], [ChannelSource]. */
interface ByteSource {
    val size: Long

    /** Up to [length] bytes at [offset] (fewer only at end of data). */
    fun read(offset: Long, length: Int): ByteArray
}

class BytesSource(private val data: ByteArray) : ByteSource {
    override val size: Long get() = data.size.toLong()

    override fun read(offset: Long, length: Int): ByteArray {
        val start = offset.coerceIn(0, size).toInt()
        val end = (offset + length).coerceIn(0, size).toInt()
        return data.copyOfRange(start, end)
    }
}

/** Reads through a [FileChannel] (on Android: from `ParcelFileDescriptor.FileInputStream.channel`). */
class ChannelSource(private val channel: FileChannel) : ByteSource {
    override val size: Long get() = channel.size()

    override fun read(offset: Long, length: Int): ByteArray {
        val buf = ByteBuffer.allocate(length)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        return buf.array().copyOf(buf.position())
    }

    companion object {
        fun <T> open(path: String, block: (ByteSource) -> T): T =
            RandomAccessFile(path, "r").use { raf -> block(ChannelSource(raf.channel)) }
    }
}

/** Content fingerprint → songId (FORMAT §1.1). Hashes the audio payload only, never tags. */
object Fingerprint {
    const val WINDOW: Int = 256 * 1024

    fun songId(src: ByteSource): String {
        val (start, end) = payloadRange(src)
        val length = end - start
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteBuffer.allocate(8).putLong(length).array())
        if (length <= 2L * WINDOW) {
            digest.update(src.read(start, length.toInt()))
        } else {
            digest.update(src.read(start, WINDOW))
            digest.update(src.read(end - WINDOW, WINDOW))
        }
        return toHex(digest.digest()).substring(0, 32)
    }

    /** [start, end) of the audio payload; the whole file if parsing fails. */
    fun payloadRange(src: ByteSource): Pair<Long, Long> {
        val range = try {
            detect(src)
        } catch (_: ParseError) {
            null
        }
        if (range == null || range.first >= range.second) return 0L to src.size
        return range
    }

    private const val HEX = "0123456789abcdef"

    private fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(HEX[(b.toInt() shr 4) and 0xf])
            append(HEX[b.toInt() and 0xf])
        }
    }

    private class ParseError : Exception()

    private fun readExact(src: ByteSource, offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > src.size) throw ParseError()
        val data = src.read(offset, length)
        if (data.size != length) throw ParseError()
        return data
    }

    private fun be(b: ByteArray, from: Int, len: Int): Long {
        var v = 0L
        for (i in from until from + len) v = (v shl 8) or (b[i].toLong() and 0xff)
        return v
    }

    private fun le(b: ByteArray, from: Int, len: Int): Long {
        var v = 0L
        for (i in from + len - 1 downTo from) v = (v shl 8) or (b[i].toLong() and 0xff)
        return v
    }

    private fun ByteArray.startsWithAscii(text: String, at: Int = 0): Boolean =
        size >= at + text.length && text.indices.all { this[at + it] == text[it].code.toByte() }

    private fun detect(src: ByteSource): Pair<Long, Long> {
        val size = src.size
        val start = skipId3v2(src, 0)
        val head = src.read(start, minOf(12L, size - start).toInt())
        return when {
            head.startsWithAscii("fLaC") -> stripTrailing(src, flacAudioStart(src, start), size)
            head.startsWithAscii("RIFF") && head.startsWithAscii("WAVE", 8) -> wavData(src, start)
            head.startsWithAscii("ftyp", 4) -> mp4Mdat(src, start)
            else -> stripTrailing(src, start, size)
        }
    }

    private fun skipId3v2(src: ByteSource, from: Long): Long {
        var offset = from
        while (offset + 10 <= src.size && src.read(offset, 3).startsWithAscii("ID3")) {
            val header = readExact(src, offset, 10)
            var tagSize = 0L
            for (i in 6 until 10) {
                val b = header[i].toInt() and 0xff
                if (b >= 0x80) throw ParseError()
                tagSize = (tagSize shl 7) or b.toLong()
            }
            val footer = if (header[5].toInt() and 0x10 != 0) 10 else 0
            offset += 10 + tagSize + footer
            if (offset > src.size) throw ParseError()
        }
        return offset
    }

    private fun stripTrailing(src: ByteSource, start: Long, initialEnd: Long): Pair<Long, Long> {
        var end = initialEnd
        while (true) {
            if (end - start >= 128 && readExact(src, end - 128, 3).startsWithAscii("TAG")) {
                end -= 128
                continue
            }
            if (end - start >= 32 && readExact(src, end - 32, 8).startsWithAscii("APETAGEX")) {
                val footer = readExact(src, end - 32, 32)
                val tagSize = le(footer, 12, 4)
                val flags = le(footer, 20, 4)
                val total = tagSize + if (flags and 0x80000000L != 0L) 32 else 0
                if (tagSize < 32 || total > end - start) throw ParseError()
                end -= total
                continue
            }
            return start to end
        }
    }

    private fun flacAudioStart(src: ByteSource, start: Long): Long {
        var offset = start + 4
        while (true) {
            val header = readExact(src, offset, 4)
            offset += 4 + be(header, 1, 3)
            if (offset > src.size) throw ParseError()
            if (header[0].toInt() and 0x80 != 0) return offset
        }
    }

    private fun wavData(src: ByteSource, start: Long): Pair<Long, Long> {
        var offset = start + 12
        while (offset + 8 <= src.size) {
            val header = readExact(src, offset, 8)
            val chunkSize = le(header, 4, 4)
            if (header.startsWithAscii("data")) return (offset + 8) to minOf(offset + 8 + chunkSize, src.size)
            offset += 8 + chunkSize + (chunkSize and 1)
        }
        throw ParseError()
    }

    private fun mp4Mdat(src: ByteSource, start: Long): Pair<Long, Long> {
        var offset = start
        var best: Pair<Long, Long>? = null
        while (offset + 8 <= src.size) {
            val header = readExact(src, offset, 8)
            var boxSize = be(header, 0, 4)
            var headerLen = 8L
            if (boxSize == 1L) {
                boxSize = be(readExact(src, offset + 8, 8), 0, 8)
                headerLen = 16
            } else if (boxSize == 0L) {
                boxSize = src.size - offset
            }
            if (boxSize < headerLen) throw ParseError()
            val content = (offset + headerLen) to minOf(offset + boxSize, src.size)
            if (header.startsWithAscii("mdat", 4) &&
                (best == null || content.second - content.first > best.second - best.first)
            ) {
                best = content
            }
            offset += boxSize
        }
        return best ?: throw ParseError()
    }
}
