package app.setmusicplayer.core

/** Identifiers (FORMAT §1). */
object Ids {
    /** Reserved id of the built-in *All songs* playlist. */
    const val ALL: String = "all"

    private const val CROCKFORD = "0123456789abcdefghjkmnpqrstvwxyz"
    private const val DEVICE_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    /** 128 random bits as 26 lowercase Crockford base32 chars, most significant first. */
    fun newPlaylistId(rng: RandomSource): String {
        val hi = rng.nextU64()
        val lo = rng.nextU64()
        val chars = CharArray(26)
        for (i in 0 until 26) {
            val bit = 5 * i
            val value = when {
                bit + 5 <= 64 -> (lo ushr bit) and 31
                bit >= 64 -> (hi ushr (bit - 64)) and 31
                else -> ((lo ushr bit) or (hi shl (64 - bit))) and 31
            }
            chars[25 - i] = CROCKFORD[value.toInt()]
        }
        return String(chars)
    }

    fun newDeviceId(rng: RandomSource): String =
        buildString { repeat(10) { append(DEVICE_ALPHABET[rng.nextInt(36)]) } }
}
