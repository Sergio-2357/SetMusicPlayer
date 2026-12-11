package app.setmusicplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** EBU R128 reference: a 997 Hz stereo sine at −23 dBFS measures −23 LUFS. */
class LevelMeterTest {
    private fun sine(rate: Int, dbfs: Double, seconds: Int, hz: Double = 997.0): Levels {
        val amplitude = 10.0.pow(dbfs / 20)
        val meter = LevelMeter(rate, 2)
        val chunk = FloatArray(2 * 1000)
        var n = 0L
        repeat(rate * seconds / 1000) {
            for (f in 0 until 1000) {
                val x = (amplitude * sin(2 * PI * hz * n++ / rate)).toFloat()
                chunk[2 * f] = x
                chunk[2 * f + 1] = x
            }
            meter.add(chunk, 1000)
        }
        return meter.result()
    }

    @Test
    fun `a sine at -23 dBFS measures -23 LUFS at any sample rate`() {
        for (rate in listOf(44_100, 48_000)) {
            val levels = sine(rate, -23.0, 20)
            assertEquals("rate $rate", -23.0, levels.loudness!!, 0.1)
            assertEquals(10.0.pow(-23.0 / 20).toFloat(), levels.peak, 1e-3f)
        }
    }

    @Test
    fun `quiet passages below the gates do not count`() {
        val meter = LevelMeter(48_000, 2)
        meter.add(FloatArray(2 * 48_000 * 5), 48_000 * 5) // 5 s of silence
        assertNull(meter.result().loudness)
        assertEquals(0f, meter.result().peak)
    }
}
