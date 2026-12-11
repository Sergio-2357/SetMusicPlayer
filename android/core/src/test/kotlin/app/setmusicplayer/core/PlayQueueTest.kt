package app.setmusicplayer.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlayQueueTest {
    private val songs = listOf("a", "b", "c")

    @Test
    fun `upcoming tells what plays after the current song, without changing anything`() {
        val inOrder = PlayQueue(songs, PlayMode.IN_ORDER, SplitMix64(1), "c")
        assertEquals("a", inOrder.upcoming())
        assertEquals("c", inOrder.current)
        assertEquals("b", PlayQueue(songs, PlayMode.REPEAT_ONE, SplitMix64(1), "b").upcoming())

        // Shuffle: the permutation's next song, then nothing once the round is used up.
        val shuffle = PlayQueue(songs, PlayMode.SHUFFLE, SplitMix64(7))
        val twin = PlayQueue(songs, PlayMode.SHUFFLE, SplitMix64(7))
        assertEquals(twin.next(), shuffle.upcoming())
        shuffle.next()
        assertEquals(twin.next(), shuffle.upcoming())
        shuffle.next()
        assertNull(shuffle.upcoming())
        // Asking drew nothing from the random source: both queues still agree.
        assertEquals(twin.next(), shuffle.next())
    }
}
