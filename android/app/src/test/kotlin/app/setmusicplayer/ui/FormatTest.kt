package app.setmusicplayer.ui

import app.setmusicplayer.ui.common.Format
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test
    fun durations() {
        assertEquals("0:00", Format.duration(0))
        assertEquals("0:59", Format.duration(59_999))
        assertEquals("3:25", Format.duration(205_000))
        assertEquals("59:59", Format.duration(3_599_000))
        assertEquals("1:02:03", Format.duration(3_723_000))
    }
}
