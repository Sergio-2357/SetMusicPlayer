package app.setmusicplayer.library

import android.graphics.Bitmap
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.setmusicplayer.data.media.CoverReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoversTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir get() = File(tmp.root, "covers")

    private fun index(): FileIndex = FileIndex(File(tmp.root, "index.json")).apply {
        load()
        applyScan(listOf("withCover", "noCover").map { ScannedFile(it, "$it.mp3", 100, 1, 1, it, "", 1000) })
        setSongId("withCover", "s1")
        setSongId("noCover", "s2")
        publish()
    }

    /** Loads a cover and waits for the answer. */
    private fun Covers.await(songId: String, sizePx: Int): Bitmap? {
        var done = false
        var result: Bitmap? = null
        load(songId, sizePx) { result = it; done = true }
        val until = System.currentTimeMillis() + 5_000
        while (!done) {
            check(System.currentTimeMillis() < until) { "no answer for $songId" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        return result
    }

    @Test
    fun `reads a cover once, shrinks it and keeps it on disk`() {
        var reads = 0
        val index = index()
        val covers = Covers(dir, index, CoverReader { key -> reads++; if (key == "withCover") TestCovers.png(1) else null })

        val big = covers.await("s1", 600)
        assertNotNull(big)
        assertEquals(600, big!!.width) // 800 px picture stored at 600
        val small = covers.await("s1", 120)
        assertTrue(small!!.width in 120..300)
        assertNull(covers.await("s2", 120))
        assertEquals(0L, File(dir, "s2.jpg").length())
        assertEquals(2, reads)

        // Another start of the app: answers come from disk, no file is read again.
        val again = Covers(dir, index, CoverReader { error("read again") })
        assertNotNull(again.await("s1", 120))
        assertNull(again.await("s2", 120))
    }

    @Test
    fun `a song without a local file yet is asked again later`() {
        var reads = 0
        val covers = Covers(dir, index(), CoverReader { reads++; TestCovers.png(2) })
        assertNull(covers.await("elsewhere", 120))
        assertEquals(0, reads)
        assertTrue(!File(dir, "elsewhere.jpg").exists())
    }
}
