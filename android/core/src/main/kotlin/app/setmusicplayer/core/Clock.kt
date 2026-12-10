package app.setmusicplayer.core

/**
 * Hybrid logical clock (FORMAT §2, SEMANTICS §1). Clocks are plain strings whose
 * fixed-width format makes string comparison equal to clock order.
 */
object Hlc {
    private val PATTERN = Regex("^(\\d{13})-([0-9a-f]{4})-([a-z0-9]{10})$")
    const val MAX_COUNTER: Int = 0xFFFF

    data class Parts(val millis: Long, val counter: Int, val deviceId: String)

    fun format(millis: Long, counter: Int, deviceId: String): String =
        // Built by hand: String.format would use locale-specific digits on some devices.
        millis.toString().padStart(13, '0') + "-" + counter.toString(16).padStart(4, '0') + "-" + deviceId

    fun parse(hlc: String): Parts {
        val m = PATTERN.matchEntire(hlc) ?: throw IllegalArgumentException("invalid HLC: '$hlc'")
        return Parts(m.groupValues[1].toLong(), m.groupValues[2].toInt(16), m.groupValues[3])
    }

    fun isValid(value: String): Boolean = PATTERN.matches(value)
}

/** Generates strictly increasing clocks for one device. Not thread-safe: use from one thread. */
class HlcClock(
    val deviceId: String,
    private val wall: () -> Long = System::currentTimeMillis,
    last: String? = null,
) {
    private var millis: Long
    private var counter: Int

    init {
        if (last == null) {
            millis = 0
            counter = 0
        } else {
            val parts = Hlc.parse(last)
            millis = parts.millis
            counter = parts.counter
        }
    }

    val last: String get() = Hlc.format(millis, counter, deviceId)

    fun now(): String {
        val w = wall()
        if (w > millis) {
            millis = w
            counter = 0
        } else {
            counter++
            if (counter > Hlc.MAX_COUNTER) {
                millis++
                counter = 0
            }
        }
        return last
    }

    fun observe(hlc: String) {
        val p = Hlc.parse(hlc)
        if (p.millis > millis || (p.millis == millis && p.counter > counter)) {
            millis = p.millis
            counter = p.counter
        }
    }
}
