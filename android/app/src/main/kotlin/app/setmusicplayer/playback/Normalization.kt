package app.setmusicplayer.playback

import kotlin.math.min
import kotlin.math.pow

/** Volume normalization (SEMANTICS §14): makes songs play at the same volume. */
enum class Normalization(val json: String) {
    OFF("off"),

    /** Same loudness: every song at [TARGET_LUFS], as far as its peak allows. */
    LOUDNESS("loudness"),

    /** Same peak: every song's highest sample at full scale. */
    PEAK("peak"),
    ;

    /** The gain for a song with [levels] (1 when off). */
    fun gain(levels: Levels): Float {
        if (this == OFF || levels.peak <= 0f) return 1f
        val headroom = 1.0 / levels.peak
        val gain = when (this) {
            LOUDNESS -> levels.loudness?.let { min(10.0.pow((TARGET_LUFS - it) / 20), headroom) } ?: 1.0
            else -> headroom
        }
        return min(gain, MAX_GAIN).toFloat()
    }

    companion object {
        const val TARGET_LUFS = -14.0

        /** +12 dB at most, so near-silent songs are not blown up. */
        val MAX_GAIN = 10.0.pow(12.0 / 20)

        fun fromJson(value: String?): Normalization = entries.firstOrNull { it.json == value } ?: OFF
    }
}
