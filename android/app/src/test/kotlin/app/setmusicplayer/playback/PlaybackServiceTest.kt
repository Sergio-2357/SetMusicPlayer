package app.setmusicplayer.playback

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.setmusicplayer.App
import app.setmusicplayer.AppContainer
import app.setmusicplayer.core.ByteSource
import app.setmusicplayer.core.Command
import app.setmusicplayer.core.Ids
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.library.FileOpener
import app.setmusicplayer.library.MediaSource
import app.setmusicplayer.library.ScannedFile
import app.setmusicplayer.ui.player.MediaControllerRemote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Two short WAV files in the app's cache, reported as the phone's audio. */
class ServiceTestApp : App() {
    override fun createContainer(): AppContainer {
        val files = listOf("Low" to 220.0, "High" to 440.0).mapIndexed { i, (name, hz) ->
            val file = File(cacheDir, "$name.wav").apply { writeBytes(wav(hz, seconds = 3)) }
            ScannedFile(file.toURI().toString(), file.name, file.length(), 1, i.toLong(), name, "Test", 3000)
        }
        val opener = object : FileOpener {
            override fun <T> open(key: String, block: (ByteSource) -> T): T =
                block(app.setmusicplayer.core.BytesSource(File(java.net.URI(key)).readBytes()))
        }
        return AppContainer(this, MediaSource { files }, opener)
    }

    private fun wav(hz: Double, seconds: Int, rate: Int = 8000): ByteArray {
        val samples = rate * seconds
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) pcm.putShort((Math.sin(2 * Math.PI * hz * i / rate) * 8000).toInt().toShort())
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
        }
        return ByteArrayOutputStream().apply { write(header.array()); write(pcm.array()) }.toByteArray()
    }
}

/** The real service (ExoPlayer + media session) driven through the app's MediaController remote. */
@RunWith(AndroidJUnit4::class)
@Config(application = ServiceTestApp::class, sdk = [35])
class PlaybackServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<ServiceTestApp>()

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `plays a list, skips, changes mode and sets the timer through the session`() {
        val container = app.container
        container.scanner.requestScan()
        waitFor("scan") { container.catalog.value?.newSongs?.size == 2 }
        runBlocking {
            for (song in container.catalog.value!!.newSongs) {
                container.library.execute(Command.MarkSong(song.id, container.catalog.value!!.candidateMeta(song.id)!!))
            }
        }
        waitFor("marked") { container.catalog.value?.allSongs?.size == 2 }

        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE)),
        )
        val remote = MediaControllerRemote(app)
        remote.connect()

        waitFor("connected") { remote.isConnected }
        var result: Boolean? = null
        remote.playList(Ids.ALL, null) { result = it }
        waitFor("play result") { result != null }
        assertEquals(true, result)
        waitFor("playing") { remote.state.value.songId != null }
        val first = remote.state.value.songId
        // The screens must hear that music plays (progress bar), and the service must
        // be in the foreground so it survives the app going to the background.
        waitFor("screens see playing") { remote.state.value.isPlaying }
        waitFor("foreground") { shadowOf(service).lastForegroundNotification != null }
        assertEquals(container.catalog.value!!.allSongs.first().id, first)
        assertNull(remote.state.value.timer)

        remote.next()
        waitFor("next song") { remote.state.value.songId != first }
        assertNotEquals(first, remote.state.value.songId)

        // A song that ends on its own (here in shuffle, as reported): the screens must follow.
        remote.setMode(PlayMode.SHUFFLE)
        waitFor("shuffle") { remote.state.value.mode == PlayMode.SHUFFLE }
        val beforeEnd = remote.state.value.songId
        val exo = PlaybackService::class.java.getDeclaredField("player").apply { isAccessible = true }.get(service) as androidx.media3.exoplayer.ExoPlayer
        // What a user does: pause, play, seek; then the song ends on its own. The real end
        // can't happen here (no audio clock), so call what ExoOutput calls at that moment.
        remote.togglePlayPause()
        waitFor("paused") { !remote.state.value.isPlaying }
        remote.togglePlayPause()
        waitFor("resumed") { remote.state.value.isPlaying }
        remote.seekTo(1000)
        shadowOf(Looper.getMainLooper()).idle()
        val engine = PlaybackService::class.java.getDeclaredField("engine").apply { isAccessible = true }.get(service) as PlaybackEngine
        engine.onTrackEnded()
        waitFor("song ends") { exo.currentMediaItem?.mediaId != beforeEnd }
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        waitFor("screens follow the song change") {
            remote.state.value.songId == exo.currentMediaItem?.mediaId && remote.state.value.isPlaying && remote.state.value.positionMs < 3000
        }

        // The song changes while the app is away (here: with no screen connected);
        // coming back, the screens show the new song.
        val awayFrom = exo.currentMediaItem?.mediaId
        val away = MediaControllerRemote(app)
        away.connect()
        waitFor("second screen connected") { away.isConnected }
        away.disconnect()
        engine.onTrackEnded()
        waitFor("song ends while away") { exo.currentMediaItem?.mediaId != awayFrom }
        val back = MediaControllerRemote(app)
        back.connect()
        waitFor("back: screens show the new song") {
            back.state.value.songId == exo.currentMediaItem?.mediaId
        }
        back.refresh()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(exo.currentMediaItem?.mediaId, back.state.value.songId)
        back.disconnect()
        waitFor("screens follow while kept connected") { remote.state.value.songId == exo.currentMediaItem?.mediaId }

        remote.setMode(PlayMode.REPEAT_ONE)
        waitFor("mode") { remote.state.value.mode == PlayMode.REPEAT_ONE }

        remote.setTimer(20)
        waitFor("timer") { remote.state.value.timer != null }
        assertEquals(true, remote.state.value.timer!!.counting)
        assertEquals(20, remote.state.value.lastTimerMinutes)
        assertNotNull(remote.state.value.timerRemainingNow())

        remote.cancelTimer()
        waitFor("timer cancelled") { remote.state.value.timer == null }

        var combined: Boolean? = null
        remote.playExpression(Expr.SetOp("union", listOf(Expr.Ref("all"), Expr.Ref("all")))) { combined = it }
        waitFor("combination result") { combined != null }
        assertEquals(true, combined)

        var empty: Boolean? = null
        remote.playList("no-such-playlist", null) { empty = it }
        waitFor("empty result") { empty != null }
        assertEquals(false, empty)

        remote.disconnect()
    }

    @Test
    fun `the widget's play button resumes the song played last after the service was gone`() {
        val container = app.container
        container.scanner.requestScan()
        waitFor("scan") { container.catalog.value?.newSongs?.size == 2 }
        runBlocking {
            for (song in container.catalog.value!!.newSongs) {
                container.library.execute(Command.MarkSong(song.id, container.catalog.value!!.candidateMeta(song.id)!!))
            }
        }
        waitFor("marked") { container.catalog.value?.allSongs?.size == 2 }
        val second = container.catalog.value!!.allSongs[1]

        fun startService(): PlaybackService {
            val service = Robolectric.buildService(PlaybackService::class.java).create().get()
            shadowOf(app).setComponentNameAndServiceForBindService(
                ComponentName(app, PlaybackService::class.java),
                service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE)),
            )
            return service
        }

        fun press(button: String): Int {
            // As the widget does: a short-lived controller.
            val token = androidx.media3.session.SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val future = androidx.media3.session.MediaController.Builder(app, token).buildAsync()
            waitFor("connected") { future.isDone }
            val controller = future.get()
            val result = controller.sendCustomCommand(
                androidx.media3.session.SessionCommand(SessionContract.WIDGET_BUTTON, android.os.Bundle.EMPTY),
                androidx.core.os.bundleOf(SessionContract.ARG_BUTTON to button),
            )
            waitFor("button handled") { result.isDone }
            controller.release()
            return result.get().resultCode
        }

        // Nothing played yet: Play has nothing to resume.
        val first = startService()
        assertEquals(androidx.media3.session.SessionError.ERROR_BAD_VALUE, press(SessionContract.BUTTON_PLAY_PAUSE))

        val remote = MediaControllerRemote(app)
        remote.connect()
        waitFor("connected") { remote.isConnected }
        remote.playList(Ids.ALL, second.id) {}
        waitFor("playing") { remote.state.value.isPlaying }
        remote.seekTo(1500)
        shadowOf(Looper.getMainLooper()).idle()
        remote.togglePlayPause()
        waitFor("paused") { !remote.state.value.isPlaying }
        remote.disconnect()
        first.onDestroy()

        val saved = container.settings.value.lastPlayed!!
        assertEquals(second.id, saved.songId)
        assertEquals(Ids.ALL, saved.list)
        assertEquals(true, saved.positionMs >= 1500)

        // A new service with nothing loaded: Play resumes that song where it was.
        val again = startService()
        assertEquals(androidx.media3.session.SessionResult.RESULT_SUCCESS, press(SessionContract.BUTTON_PLAY_PAUSE))
        val exo = PlaybackService::class.java.getDeclaredField("player").apply { isAccessible = true }.get(again) as androidx.media3.exoplayer.ExoPlayer
        assertEquals(second.id, exo.currentMediaItem?.mediaId)
        assertEquals(true, exo.playWhenReady)
        assertEquals(true, exo.currentPosition >= 1500)

        // Play again pauses; Next moves on.
        assertEquals(androidx.media3.session.SessionResult.RESULT_SUCCESS, press(SessionContract.BUTTON_PLAY_PAUSE))
        assertEquals(false, exo.playWhenReady)
        press(SessionContract.BUTTON_NEXT)
        shadowOf(Looper.getMainLooper()).idle()
        assertNotEquals(second.id, exo.currentMediaItem?.mediaId)
        again.onDestroy()
    }
}
