package app.setmusicplayer.data.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.setmusicplayer.playback.LevelMeter
import app.setmusicplayer.playback.Levels
import java.nio.ByteOrder

/** Decodes a song file and measures its [Levels] (SEMANTICS §14). */
fun interface LevelReader {
    /** Null if the file can't be read or decoded. Slow: call it off the main thread. */
    fun read(uri: String): Levels?
}

/** [LevelReader] over the phone's own decoders (MediaExtractor + MediaCodec). */
class CodecLevelReader(private val context: Context) : LevelReader {
    override fun read(uri: String): Levels? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, Uri.parse(uri), null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(format, null, null, 0)
                start()
            }
            decode(extractor, codec)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private fun decode(extractor: MediaExtractor, codec: MediaCodec): Levels? {
        val info = MediaCodec.BufferInfo()
        var meter: LevelMeter? = null
        var channels = 0
        var floatPcm = false
        var samples = FloatArray(0)
        var inputDone = false
        var idle = 0
        while (true) {
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIndex >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(inIndex)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            // A decoder that stops answering after the input ended: use what came out.
            idle = if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) idle + 1 else 0
            if (idle > MAX_IDLE) return meter?.result()
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val out = codec.outputFormat
                    channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    meter = LevelMeter(out.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels)
                }
                outIndex >= 0 -> {
                    val buffer = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder())
                    buffer.position(info.offset).limit(info.offset + info.size)
                    val m = meter
                    if (m != null && info.size > 0) {
                        val count = if (floatPcm) info.size / 4 else info.size / 2
                        if (samples.size < count) samples = FloatArray(count)
                        if (floatPcm) {
                            buffer.asFloatBuffer().get(samples, 0, count)
                        } else {
                            val shorts = buffer.asShortBuffer()
                            for (i in 0 until count) samples[i] = shorts.get(i) / 32768f
                        }
                        m.add(samples, count / channels)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return m?.result()
                }
            }
        }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
        const val MAX_IDLE = 200
    }
}
