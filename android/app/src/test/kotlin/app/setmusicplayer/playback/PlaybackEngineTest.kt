package app.setmusicplayer.playback

import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.SplitMix64
import app.setmusicplayer.data.SettingsFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Records what the engine asks of the audio player. */
class FakeOutput : AudioOutput {
    val loaded = mutableListOf<String>()
    val volumes = mutableListOf<Float>()
    var loopsOne = false
    var pauses = 0
    override var playWhenReady = false
    override var positionMs = 0L
    var restarts = 0

    override fun seekToStart() {
        restarts++
        positionMs = 0
    }

    override fun load(track: Track, play: Boolean) {
        loaded += track.songId
        playWhenReady = play
    }

    override fun setRepeatOne(on: Boolean) {
        loopsOne = on
    }

    override fun pause() {
        pauses++
        playWhenReady = false
    }

    override fun setVolume(volume: Float) {
        volumes += volume
    }

    val volume get() = volumes.lastOrNull() ?: 1f
}

/** A clock the test moves by hand. */
class FakeScheduler : TimerScheduler {
    var time = 0L
    private var pending: Pair<Long, () -> Unit>? = null

    override fun now() = time

    override fun schedule(time: Long, action: () -> Unit) {
        pending = time to action
    }

    override fun cancel() {
        pending = null
    }

    fun advanceTo(target: Long) {
        while (true) {
            val (at, action) = pending ?: break
            if (at > target) break
            pending = null
            time = maxOf(time, at)
            action()
        }
        time = target
    }
}

class PlaybackEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val output = FakeOutput()
    private val clock = FakeScheduler()
    private val settingsFile by lazy { File(tmp.root, "settings.json") }
    private val engine by lazy { PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(42)) }
    private val tracks = listOf("a", "b", "c", "d").map { Track(it, "uri:$it", it.uppercase(), "") }

    /** Starts playback and reports that sound is coming out. */
    private fun start(startSong: String? = null) {
        assertTrue(engine.play(tracks, startSong))
        engine.onPlayingChanged(true)
    }

    @Test
    fun `in order starts at the chosen song and loops`() {
        start("c")
        repeat(4) { engine.onTrackEnded() }
        assertEquals(listOf("c", "d", "a", "b", "c"), output.loaded)
        assertFalse(output.loopsOne)
    }

    @Test
    fun `an empty list plays nothing`() {
        assertFalse(engine.play(emptyList(), null))
        assertTrue(output.loaded.isEmpty())
    }

    @Test
    fun `shuffle plays every song once per round`() {
        engine.setMode(PlayMode.SHUFFLE)
        start("b")
        repeat(7) { engine.onTrackEnded() }
        assertEquals("b", output.loaded.first())
        assertEquals(tracks.map { it.songId }.toSet(), output.loaded.take(4).toSet())
        assertEquals(tracks.map { it.songId }.toSet(), output.loaded.drop(4).toSet())
    }

    @Test
    fun `repeat one loops in the player and skips move in list order`() {
        engine.setMode(PlayMode.REPEAT_ONE)
        start("b")
        assertTrue(output.loopsOne)
        engine.next()
        engine.previous()
        engine.previous()
        assertEquals(listOf("b", "c", "b", "a"), output.loaded)
    }

    @Test
    fun `previous restarts the song after 5 seconds`() {
        start("b")
        output.positionMs = 5_001
        engine.previous()
        assertEquals(listOf("b"), output.loaded)
        assertEquals(1, output.restarts)
        engine.previous()
        assertEquals(listOf("b", "a"), output.loaded)
    }

    @Test
    fun `the play mode is remembered`() {
        engine.setMode(PlayMode.SHUFFLE)
        val again = PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(1))
        assertEquals(PlayMode.SHUFFLE, again.mode)
    }

    @Test
    fun `skipping while paused stays paused`() {
        start("a")
        output.pause()
        engine.next()
        assertEquals("b", output.loaded.last())
        assertFalse(output.playWhenReady)
    }

    @Test
    fun `unplayable files are skipped until every song failed`() {
        start("a")
        repeat(3) { engine.onTrackFailed() }
        assertEquals(listOf("a", "b", "c", "d"), output.loaded)
        assertEquals(0, output.pauses)
        engine.onTrackFailed()
        assertEquals(1, output.pauses)
    }

    @Test
    fun `the timer fades out and pauses when time is up`() {
        start()
        engine.setTimer(1)
        clock.advanceTo(59_999)
        assertEquals(0, output.pauses)
        assertEquals(1f, output.volume)

        clock.advanceTo(61_000)
        assertTrue("fading", output.volume in 0.5f..0.65f)
        clock.advanceTo(62_499)
        assertEquals(0, output.pauses)
        clock.advanceTo(62_500)
        assertEquals(1, output.pauses)
        assertEquals(1f, output.volume)
        assertNull(engine.timerInfo())

        val fade = output.volumes.dropLast(1)
        assertEquals(fade.sortedDescending(), fade)
    }

    @Test
    fun `the countdown waits while music is paused`() {
        start()
        engine.setTimer(1)
        clock.advanceTo(30_000)
        engine.onPlayingChanged(false)
        clock.advanceTo(600_000)
        assertEquals(TimerInfo(30_000, counting = false, at = 600_000), engine.timerInfo())

        engine.onPlayingChanged(true)
        clock.advanceTo(629_999)
        assertNull(output.volumes.lastOrNull { it < 1f })
        clock.advanceTo(632_500)
        assertEquals(1, output.pauses)
    }

    @Test
    fun `a timer set while paused starts counting on play`() {
        engine.setTimer(5)
        assertEquals(TimerInfo(300_000, counting = false, at = 0), engine.timerInfo())
        assertEquals(5, engine.lastTimerMinutes)
        start()
        clock.advanceTo(100_000)
        assertEquals(200_000, engine.timerInfo()!!.remainingMs)
    }

    @Test
    fun `pausing during the fade cancels the timer and restores the volume`() {
        start()
        engine.setTimer(1)
        clock.advanceTo(61_000)
        engine.onPlayingChanged(false)
        assertEquals(1f, output.volume)
        assertNull(engine.timerInfo())
        clock.advanceTo(120_000)
        assertEquals(0, output.pauses)
    }

    @Test
    fun `a song change during the fade does not interrupt it`() {
        start("a")
        engine.setTimer(1)
        clock.advanceTo(61_000)
        engine.onTrackEnded()
        clock.advanceTo(62_500)
        assertEquals(listOf("a", "b"), output.loaded)
        assertEquals(1, output.pauses)
    }

    @Test
    fun `cancelling the timer stops it`() {
        start()
        engine.setTimer(1)
        engine.cancelTimer()
        clock.advanceTo(120_000)
        assertEquals(0, output.pauses)
        assertNull(engine.timerInfo())
    }

    @Test
    fun `the app volume follows a square curve up to 100 and a straight line above`() {
        assertEquals(0f, AppVolume.gain(0))
        assertEquals(0.25f, AppVolume.gain(50), 1e-6f)
        assertEquals(1f, AppVolume.gain(100))
        assertEquals(1.5f, AppVolume.gain(150), 1e-6f)
        assertEquals(2f, AppVolume.gain(250))
        assertEquals(0, AppVolume.boostMillibels(1f))
        assertEquals(602, AppVolume.boostMillibels(2f))
    }

    @Test
    fun `the app volume is kept only when asked and limited to 100 without the boost`() {
        engine.setAppVolume(50, save = false)
        assertEquals(0.25f, output.volume, 1e-6f)
        assertEquals(100, PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(1)).appVolume)

        engine.setAppVolume(180, save = true)
        assertEquals(100, engine.appVolume)
        assertEquals(1f, output.volume)

        engine.setVolumeBoost(true)
        engine.setAppVolume(180, save = true)
        assertEquals(1.8f, output.volume, 1e-6f)
        val again = PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(1))
        assertEquals(180, again.appVolume)
        assertTrue(again.volumeBoost)

        engine.setVolumeBoost(false)
        assertEquals(100, engine.appVolume)
        assertEquals(1f, output.volume)
        assertEquals(100, SettingsFile(settingsFile).value.appVolume)
    }

    @Test
    fun `the timer fade multiplies the app volume`() {
        engine.setAppVolume(50, save = true)
        start()
        engine.setTimer(1)
        clock.advanceTo(61_000)
        assertTrue("fading", output.volume in 0.125f..0.1625f)
        clock.advanceTo(62_500)
        assertEquals(1, output.pauses)
        assertEquals(0.25f, output.volume, 1e-6f)
    }
}
