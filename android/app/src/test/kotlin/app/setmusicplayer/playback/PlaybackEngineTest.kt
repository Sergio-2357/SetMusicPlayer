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

    override fun play() {
        playWhenReady = true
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

/** Levels the test hands out by hand: [measuring] holds the requests not answered yet. */
class FakeLevels : LevelSource {
    val stored = HashMap<String, Levels>()
    val measuring = mutableListOf<Pair<Track, (Levels?) -> Unit>>()

    override fun known(songId: String) = stored[songId]

    override fun measure(track: Track, done: (Levels?) -> Unit) {
        stored[track.songId]?.let { return done(it) }
        measuring += track to done
    }

    /** Answers the oldest request for [songId] (as measured, or null: too slow). */
    fun answer(songId: String, levels: Levels?) {
        val request = measuring.first { it.first.songId == songId }
        measuring -= request
        if (levels != null) stored[songId] = levels
        request.second(levels)
    }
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
    private val levels = FakeLevels()
    private val clock = FakeScheduler()
    private val settingsFile by lazy { File(tmp.root, "settings.json") }
    private val engine by lazy { PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(42), levels) }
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
        val again = PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(1), levels)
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
        engine.setVolumeSlider(true)
        engine.setAppVolume(50, save = false)
        assertEquals(0.25f, output.volume, 1e-6f)
        assertEquals(100, PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(1), levels).appVolume)

        engine.setAppVolume(180, save = true)
        assertEquals(100, engine.appVolume)
        assertEquals(1f, output.volume)

        engine.setVolumeBoost(true)
        engine.setAppVolume(180, save = true)
        assertEquals(1.8f, output.volume, 1e-6f)
        val again = PlaybackEngine(output, clock, SettingsFile(settingsFile), SplitMix64(1), levels)
        assertEquals(180, again.appVolume)
        assertTrue(again.volumeBoost)

        engine.setVolumeBoost(false)
        assertEquals(100, engine.appVolume)
        assertEquals(1f, output.volume)
        assertEquals(100, SettingsFile(settingsFile).value.appVolume)
    }

    @Test
    fun `the timer fade multiplies the app volume`() {
        engine.setVolumeSlider(true)
        engine.setAppVolume(50, save = true)
        start()
        engine.setTimer(1)
        clock.advanceTo(61_000)
        assertTrue("fading", output.volume in 0.125f..0.1625f)
        clock.advanceTo(62_500)
        assertEquals(1, output.pauses)
        assertEquals(0.25f, output.volume, 1e-6f)
    }

    @Test
    fun `with the slider off the app volume counts as 100 percent`() {
        engine.setVolumeSlider(true)
        engine.setAppVolume(50, save = true)
        assertEquals(0.25f, output.volume, 1e-6f)
        engine.setVolumeSlider(false)
        assertEquals(1f, output.volume)
        assertEquals(50, engine.appVolume)
    }

    @Test
    fun `normalization waits for an unmeasured song, then plays it at its gain`() {
        engine.setNormalization(Normalization.LOUDNESS)
        levels.stored["b"] = Levels(peak = 1f, loudness = -8.0)
        assertTrue(engine.play(tracks, "a"))
        assertEquals(listOf("a"), output.loaded)
        assertFalse("waits paused", output.playWhenReady)

        levels.answer("a", Levels(peak = 0.5f, loudness = -20.0))
        assertTrue(output.playWhenReady)
        assertEquals(Normalization.LOUDNESS.gain(Levels(0.5f, -20.0)), output.volume, 1e-6f)
        // The next song was measured already: it starts at once, at its own gain.
        assertTrue(levels.measuring.isEmpty())
        engine.onTrackEnded()
        assertEquals("b", output.loaded.last())
        assertTrue(output.playWhenReady)
        assertEquals(0.501f, output.volume, 1e-3f)
        // ...and the one after it is measured meanwhile.
        assertEquals("c", levels.measuring.single().first.songId)
    }

    @Test
    fun `a song measured too slowly plays at its own volume, and skipping while waiting keeps playing`() {
        engine.setNormalization(Normalization.PEAK)
        engine.play(tracks, "a")
        engine.next()
        assertEquals(listOf("a", "b"), output.loaded)
        levels.answer("a", Levels(0.5f, null)) // too late: "b" is the song now
        assertFalse(output.playWhenReady)
        levels.answer("b", null)
        assertTrue(output.playWhenReady)
        assertEquals(1f, output.volume)
    }

    @Test
    fun `turning normalization on or off applies to a measured song at once`() {
        levels.stored["a"] = Levels(peak = 0.5f, loudness = -10.0)
        start("a")
        assertEquals(1f, output.volume)
        engine.setNormalization(Normalization.PEAK)
        assertEquals(2f, output.volume, 1e-6f)
        engine.setNormalization(Normalization.OFF)
        assertEquals(1f, output.volume)
    }

    @Test
    fun `normalization gains`() {
        assertEquals(1f, Normalization.OFF.gain(Levels(0.5f, -20.0)))
        assertEquals(0.501f, Normalization.LOUDNESS.gain(Levels(1f, -8.0)), 1e-3f)
        assertEquals(1.995f, Normalization.LOUDNESS.gain(Levels(0.25f, -20.0)), 1e-3f)
        assertEquals("limited by the peak", 1.25f, Normalization.LOUDNESS.gain(Levels(0.8f, -20.0)), 1e-6f)
        assertEquals(1f, Normalization.LOUDNESS.gain(Levels(0.5f, null)))
        assertEquals(2f, Normalization.PEAK.gain(Levels(0.5f, -9.0)), 1e-6f)
        assertEquals("at most +12 dB", 3.981f, Normalization.PEAK.gain(Levels(0.01f, -50.0)), 1e-3f)
        assertEquals(1f, Normalization.PEAK.gain(Levels(0f, null)))
    }

    @Test
    fun `a song counts as listened after half of it, once per pass`() {
        val listened = mutableListOf<String>()
        engine.onListened = { listened += it }
        val songs = listOf(Track("a", "uri:a", "A", "", durationMs = 60_000), Track("b", "uri:b", "B", "", durationMs = 60_000))
        assertTrue(engine.play(songs, "a"))
        engine.onPlayingChanged(true)
        clock.time = 20_000
        engine.onPlayingChanged(false) // paused at 20 s: not yet
        clock.time = 100_000
        engine.onPlayingChanged(true)
        clock.time = 110_000
        engine.onPlayingChanged(false) // 30 s in all
        assertEquals(listOf("a"), listened)
        engine.onPlayingChanged(true)
        clock.time = 140_000
        engine.onTrackEnded() // same pass: still once
        assertEquals(listOf("a"), listened)
        clock.time = 160_000
        engine.next() // "b" played for 20 s only
        assertEquals(listOf("a"), listened)
    }

    @Test
    fun `a repeat-one loop or a restart starts a new pass`() {
        val listened = mutableListOf<String>()
        engine.onListened = { listened += it }
        engine.setMode(PlayMode.REPEAT_ONE)
        start("a") // length unknown: 4 minutes count
        clock.time = PlaybackEngine.LISTEN_MAX_MS
        engine.onTrackLooped()
        clock.time += PlaybackEngine.LISTEN_MAX_MS
        output.positionMs = 10_000
        engine.previous()
        clock.time += 1_000
        engine.release()
        assertEquals(listOf("a", "a"), listened)
    }
}
