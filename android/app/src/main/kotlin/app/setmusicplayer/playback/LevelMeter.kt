package app.setmusicplayer.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tan

/**
 * How loud a song is (SEMANTICS §14): [peak] is the largest sample magnitude
 * (1 = full scale); [loudness] is the integrated loudness in LUFS, or null for
 * silence.
 */
data class Levels(val peak: Float, val loudness: Double?)

/**
 * Measures [Levels] from PCM samples: integrated loudness as in EBU R128 /
 * ITU-R BS.1770 (K-weighting, 400 ms blocks every 100 ms, absolute gate at
 * −70 LUFS, relative gate 10 LU below), and the sample peak. Every channel
 * weighs 1. Pure: feed it with [add], then read [result].
 */
class LevelMeter(sampleRate: Int, private val channels: Int) {
    private val shelf = Biquad.shelf(sampleRate.toDouble())
    private val highPass = Biquad.highPass(sampleRate.toDouble())
    private val filters = List(channels) { shelf.copy() to highPass.copy() }

    /** Frames per 100 ms step; a block is four steps. */
    private val stepFrames = max(1, sampleRate / 10)
    private var framesInStep = 0
    private val stepSum = DoubleArray(channels)

    /** Mean square of each finished 100 ms step (summed over channels). */
    private val steps = ArrayList<Double>()
    private var peak = 0f

    /** Adds [frames] interleaved frames from [samples] (−1..1). */
    fun add(samples: FloatArray, frames: Int) {
        var i = 0
        repeat(frames) {
            for (c in 0 until channels) {
                val x = samples[i++]
                peak = max(peak, abs(x))
                val (a, b) = filters[c]
                val y = b.process(a.process(x.toDouble()))
                stepSum[c] += y * y
            }
            if (++framesInStep == stepFrames) {
                steps += stepSum.sum() / stepFrames
                stepSum.fill(0.0)
                framesInStep = 0
            }
        }
    }

    fun result(): Levels {
        val blocks = (0..steps.size - BLOCK_STEPS).map { start -> (start until start + BLOCK_STEPS).sumOf { steps[it] } / BLOCK_STEPS }
        val audible = blocks.filter { loudness(it) > ABSOLUTE_GATE }
        if (audible.isEmpty()) return Levels(peak, null)
        val relativeGate = loudness(audible.average()) - RELATIVE_GATE
        val gated = audible.filter { loudness(it) > relativeGate }
        return Levels(peak, loudness(gated.average()))
    }

    private fun loudness(meanSquare: Double) = -0.691 + 10 * log10(meanSquare)

    /** A second-order IIR filter (direct form I), normalized so a0 = 1. */
    private data class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }

        companion object {
            // BS.1770 K-weighting for any sample rate (the constants of libebur128).
            fun shelf(rate: Double): Biquad {
                val f0 = 1681.974450955533
                val gainDb = 3.999843853973347
                val q = 0.7071752369554196
                val k = tan(PI * f0 / rate)
                val vh = 10.0.pow(gainDb / 20)
                val vb = vh.pow(0.4996667741545416)
                val a0 = 1 + k / q + k * k
                return Biquad(
                    (vh + vb * k / q + k * k) / a0,
                    2 * (k * k - vh) / a0,
                    (vh - vb * k / q + k * k) / a0,
                    2 * (k * k - 1) / a0,
                    (1 - k / q + k * k) / a0,
                )
            }

            fun highPass(rate: Double): Biquad {
                val f0 = 38.13547087602444
                val q = 0.5003270373238773
                val k = tan(PI * f0 / rate)
                val a0 = 1 + k / q + k * k
                return Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
            }
        }
    }

    private companion object {
        const val BLOCK_STEPS = 4
        const val ABSOLUTE_GATE = -70.0
        const val RELATIVE_GATE = 10.0
    }
}
