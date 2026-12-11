package app.setmusicplayer.core

import java.security.SecureRandom

/**
 * Random sources (SEMANTICS §12). Production code uses [SecureRandomSource];
 * tests use [SplitMix64] so Kotlin and Python produce identical sequences.
 */
interface RandomSource {
    /** 64 random bits. */
    fun nextU64(): Long

    /** Uniform-ish integer in [0, bound), from the upper 32 bits of [nextU64]. */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        return (((nextU64() ushr 32) * bound) ushr 32).toInt()
    }
}

class SplitMix64(seed: Long) : RandomSource {
    private var state = seed

    override fun nextU64(): Long {
        state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
        return z xor (z ushr 31)
    }
}

class SecureRandomSource(private val random: SecureRandom = SecureRandom()) : RandomSource {
    override fun nextU64(): Long = random.nextLong()
}
