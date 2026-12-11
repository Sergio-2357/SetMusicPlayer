package app.setmusicplayer.playback

import kotlin.math.log10

/**
 * The app's own volume (SEMANTICS §13). It multiplies the phone's volume, for
 * fine control where the phone's steps are big. The slider is in percent; the
 * sleep timer's fade multiplies with it.
 */
object AppVolume {
    const val DEFAULT = 100
    const val MAX = 100

    /** The slider's top when "Volume up to 200%" is on. */
    const val MAX_BOOSTED = 200

    fun max(boost: Boolean) = if (boost) MAX_BOOSTED else MAX

    /**
     * The gain for a slider value. Up to 100 % it is squared, so the low end, where
     * small changes are loud, gets most of the slider; above 100 % it grows
     * linearly to 2× (+6 dB) at 200 %.
     */
    fun gain(percent: Int): Float {
        val p = percent.coerceIn(0, MAX_BOOSTED) / 100f
        return if (p <= 1f) p * p else p
    }

    /** A gain above 1 in millibels (for Android's LoudnessEnhancer). */
    fun boostMillibels(gain: Float): Int = if (gain <= 1f) 0 else (2000 * log10(gain)).toInt()
}
