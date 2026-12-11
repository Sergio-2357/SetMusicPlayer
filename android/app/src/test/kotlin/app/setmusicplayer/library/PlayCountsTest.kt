package app.setmusicplayer.library

import app.setmusicplayer.core.PlayStat
import app.setmusicplayer.core.Plays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlayCountsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "plays.json") }

    @Test
    fun `listens wait for upload and everything survives a restart`() {
        val counts = PlayCounts(file)
        assertNull(counts.pendingUpload("me"))
        counts.record("s1", Plays.EPOCH_MS)
        counts.record("s1", Plays.EPOCH_MS)
        val (json, version) = counts.pendingUpload("me")!!
        assertEquals(PlayStat(2, 2_000_000, Plays.EPOCH_MS), Plays.decodeFile(kotlinx.serialization.json.Json.parseToJsonElement(json)).songs["s1"])
        counts.replace(Plays.File("pc", mapOf("s2" to PlayStat(1, 1_000_000, Plays.EPOCH_MS))), "me")
        counts.replace(Plays.File("me", mapOf("s3" to PlayStat(9, 1, 0))), "me") // its own file: ignored
        counts.markUploaded(version)
        assertNull(counts.pendingUpload("me"))

        val again = PlayCounts(file)
        assertNull(again.pendingUpload("me"))
        assertEquals(mapOf("s1" to 2.0, "s2" to 1.0), Plays.weights(again.state.value.byDevice("me")))

        again.forgetDrive()
        assertEquals(mapOf("s1" to 2.0), Plays.weights(PlayCounts(file).state.value.byDevice("me")))
        assertEquals(version, again.pendingUpload("me")!!.second)
    }
}
