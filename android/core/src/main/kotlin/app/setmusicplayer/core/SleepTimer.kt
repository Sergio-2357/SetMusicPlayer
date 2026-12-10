package app.setmusicplayer.core

/**
 * Sleep timer state machine (SEMANTICS §8). Pure: callers pass the current
 * monotonic time in milliseconds and carry out the returned effects.
 */
class SleepTimer {
    enum class State(val json: String) { IDLE("idle"), RUNNING("running"), FROZEN("frozen"), FADING("fading") }

    enum class Effect(val json: String) { START_FADE("start_fade"), PAUSE("pause"), RESTORE_VOLUME("restore_volume") }

    var state: State = State.IDLE
        private set
    private var remaining = 0L
    private var since = 0L
    private var fadeStarted = 0L

    fun set(minutes: Int, now: Long, playing: Boolean): List<Effect> {
        require(minutes >= 1) { "minutes must be >= 1" }
        val effects = if (state == State.FADING) listOf(Effect.RESTORE_VOLUME) else emptyList()
        remaining = minutes * 60_000L
        if (playing) {
            state = State.RUNNING
            since = now
        } else {
            state = State.FROZEN
        }
        return effects
    }

    fun cancel(@Suppress("UNUSED_PARAMETER") now: Long): List<Effect> {
        val effects = if (state == State.FADING) listOf(Effect.RESTORE_VOLUME) else emptyList()
        state = State.IDLE
        return effects
    }

    fun onPlaying(now: Long): List<Effect> {
        when (state) {
            State.FROZEN -> {
                state = State.RUNNING
                since = now
            }
            State.FADING -> {
                state = State.IDLE
                return listOf(Effect.RESTORE_VOLUME)
            }
            else -> Unit
        }
        return emptyList()
    }

    fun onPaused(now: Long): List<Effect> {
        when (state) {
            State.RUNNING -> {
                remaining = maxOf(0L, remaining - (now - since))
                state = State.FROZEN
            }
            State.FADING -> {
                state = State.IDLE
                return listOf(Effect.RESTORE_VOLUME)
            }
            else -> Unit
        }
        return emptyList()
    }

    fun tick(now: Long): List<Effect> {
        if (state == State.RUNNING && now >= since + remaining) {
            state = State.FADING
            fadeStarted = now
            return listOf(Effect.START_FADE)
        }
        if (state == State.FADING && now >= fadeStarted + FADE_MS) {
            state = State.IDLE
            return listOf(Effect.PAUSE, Effect.RESTORE_VOLUME)
        }
        return emptyList()
    }

    fun remainingMs(now: Long): Long? = when (state) {
        State.RUNNING -> maxOf(0L, remaining - (now - since))
        State.FROZEN -> remaining
        State.FADING -> 0L
        State.IDLE -> null
    }

    fun volume(now: Long): Float =
        if (state != State.FADING) 1f else (1f - (now - fadeStarted).toFloat() / FADE_MS).coerceIn(0f, 1f)

    /** When [tick] must next be called (fade steps in between are up to the driver). */
    fun nextDeadline(): Long? = when (state) {
        State.RUNNING -> since + remaining
        State.FADING -> fadeStarted + FADE_MS
        else -> null
    }

    companion object {
        const val FADE_MS: Long = 2500
    }
}
