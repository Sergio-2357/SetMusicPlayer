package app.setmusicplayer.core

enum class PlayMode(val json: String) {
    IN_ORDER("in_order"),
    SHUFFLE("shuffle"),
    REPEAT_ONE("repeat_one");

    companion object {
        fun fromJson(value: String): PlayMode =
            entries.firstOrNull { it.json == value } ?: throw IllegalArgumentException("unknown play mode: $value")
    }
}

/**
 * Which song plays now and next (SEMANTICS §7). Pure: the random source is injected.
 * [next]/[previous] are user skips; [trackEnded] is the natural end of a song
 * (which repeats it in [PlayMode.REPEAT_ONE]).
 */
class PlayQueue(songs: List<String>, mode: PlayMode, private val rng: RandomSource, start: String? = null) {
    val songs: List<String> = songs.toList()
    var mode: PlayMode = mode
        private set

    private var index: Int
    private var order: IntArray = IntArray(0)
    private var orderPos = 0

    init {
        require(this.songs.isNotEmpty()) { "cannot play an empty list" }
        val startIndex = if (start != null) this.songs.indexOf(start) else -1
        index = if (startIndex >= 0) startIndex else 0
        if (mode == PlayMode.SHUFFLE) newOrder(if (startIndex >= 0) startIndex else null)
    }

    val current: String get() = songs[index]

    fun next(): String {
        val n = songs.size
        if (mode == PlayMode.SHUFFLE) {
            orderPos++
            if (orderPos == n) {
                val o = shuffled()
                if (n > 1 && o[0] == index) o.swap(0, n - 1)
                order = o
                orderPos = 0
            }
            index = order[orderPos]
        } else {
            index = (index + 1) % n
        }
        return current
    }

    fun previous(): String {
        val n = songs.size
        if (mode == PlayMode.SHUFFLE) {
            orderPos = (orderPos - 1 + n) % n
            index = order[orderPos]
        } else {
            index = (index - 1 + n) % n
        }
        return current
    }

    /**
     * The song that plays when the current one ends on its own, without changing
     * anything; null when it is not decided yet (shuffle, at the end of a round).
     */
    fun upcoming(): String? = when {
        mode == PlayMode.REPEAT_ONE -> current
        mode == PlayMode.SHUFFLE -> if (orderPos + 1 < songs.size) songs[order[orderPos + 1]] else null
        else -> songs[(index + 1) % songs.size]
    }

    fun trackEnded(): String = if (mode == PlayMode.REPEAT_ONE) current else next()

    fun setMode(newMode: PlayMode) {
        if (newMode == PlayMode.SHUFFLE && mode != PlayMode.SHUFFLE) newOrder(index)
        mode = newMode
    }

    /** Fisher–Yates: for i from n-1 down to 1, swap a[i] with a[nextInt(i+1)]. */
    private fun shuffled(): IntArray {
        val a = IntArray(songs.size) { it }
        for (i in a.size - 1 downTo 1) a.swap(i, rng.nextInt(i + 1))
        return a
    }

    private fun newOrder(first: Int?) {
        val o = shuffled()
        if (first != null) o.swap(0, o.indexOf(first))
        order = o
        orderPos = 0
        index = o[0]
    }

    private fun IntArray.swap(i: Int, j: Int) {
        val t = this[i]
        this[i] = this[j]
        this[j] = t
    }
}
