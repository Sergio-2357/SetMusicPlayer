package app.setmusicplayer.ui

import android.Manifest
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.setmusicplayer.App
import app.setmusicplayer.AppContainer
import app.setmusicplayer.R
import app.setmusicplayer.core.BytesSource
import app.setmusicplayer.core.ByteSource
import app.setmusicplayer.core.Command
import app.setmusicplayer.core.Expr
import app.setmusicplayer.core.PlayMode
import app.setmusicplayer.core.PlaylistKind
import app.setmusicplayer.core.SetOperators
import app.setmusicplayer.ui.common.PlaylistActions
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.ui.common.SongActions
import app.setmusicplayer.library.FileOpener
import app.setmusicplayer.library.MediaSource
import app.setmusicplayer.library.ScannedFile
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import app.setmusicplayer.data.media.CoverReader
import app.setmusicplayer.library.TestCovers
import app.setmusicplayer.playback.Normalization

/** Fake phone: a few audio files, read as their key's bytes. */
class TestApp : App() {
    override fun createContainer() = object : AppContainer(this, FakeMedia, FakeOpener) {
        override fun createPlayerRemote() = FakePlayerRemote(this)

        // Two songs have covers (files 2 and 5); the others show the music-note icon.
        override fun createCoverReader() = CoverReader { key -> if (key == "2" || key == "5") TestCovers.png(key.toInt()) else null }
    }

    object FakeMedia : MediaSource {
        val files = listOf(
            file("1", "Morning Run", "The Pacers", 201_000),
            file("2", "Canción de la noche", "Luna Roja", 245_000),
            file("3", "Slow Tide", "Harbor Lights", 312_000),
            file("4", "Paper Planes", "Northbound", 188_000),
            file("5", "Night Drive", "Neon Avenue", 276_000),
            file("6", "Interlude", "", 93_000),
        )

        override fun query() = files

        private fun file(key: String, title: String, artist: String, ms: Long) =
            ScannedFile(key, "$title.mp3", 100, 1, key.toLong(), title, artist, ms)
    }

    object FakeOpener : FileOpener {
        override fun <T> open(key: String, block: (ByteSource) -> T): T = block(BytesSource(("audio-$key").toByteArray()))
    }
}

/**
 * Walks through the screens like a user would, checking the results
 * and saving screenshots to app/build/screenshots (for comparing with the PC page).
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [35], qualifiers = "w393dp-h851dp-xhdpi")
class ScreensTest {
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val container get() = app.container
    private val catalog: Catalog get() = container.catalog.value!!

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            idle()
            if (condition()) break
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(20)
        }
        Thread.sleep(50)
        idle()
    }

    private fun shot(name: String) {
        idle()
        captureScreenRoboImage("$name.png")
    }

    private fun MainActivity.screen(): Fragment =
        supportFragmentManager.fragments.last { it.isVisible && it.id == R.id.content }

    private fun Fragment.list(): RecyclerView = requireView().findViewById(R.id.list)

    private fun RecyclerView.row(title: String): View {
        idle()
        measureAndLayout()
        val adapter = adapter!!
        for (i in 0 until adapter.itemCount) {
            val holder = findViewHolderForAdapterPosition(i) ?: continue
            if (holder.itemView.findViewById<android.widget.TextView>(R.id.title).text == title) return holder.itemView
        }
        error("no row \"$title\"")
    }

    private fun View.measureAndLayout() {
        val root = rootView
        root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.width, root.height)
    }

    private fun MainActivity.tab(id: Int) {
        findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.nav).selectedItemId = id
        idle()
    }

    private fun Fragment.sheet(tag: String): DialogFragment = childFragmentManager.findFragmentByTag(tag) as DialogFragment

    /** Snackbars never time out here (the clock is frozen): remove them before a screenshot. */
    private fun MainActivity.clearSnackbars() {
        fun visit(v: View) {
            if (v is com.google.android.material.snackbar.Snackbar.SnackbarLayout) {
                (v.parent as ViewGroup).removeView(v)
                return
            }
            if (v is ViewGroup) (v.childCount - 1 downTo 0).forEach { visit(v.getChildAt(it)) }
        }
        visit(window.decorView)
        idle()
    }

    private fun latestAlert(): AlertDialog = ShadowDialog.getLatestDialog() as AlertDialog

    @Test
    fun walkthrough() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                waitFor("library") { container.catalog.value != null }
                shot("01_playlists_empty")

                a.tab(R.id.tab_new)
                shot("02_new_permission")

                shadowOf(app as Application).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
                container.scanner.requestScan()
                waitFor("scan") { catalog.newSongs.size == TestApp.FakeMedia.files.size }
                runBlocking {
                    for (name in listOf("Workout", "Road trip", "Chill")) container.library.execute(Command.CreateStaticPlaylist(name))
                }
                a.screen().onResume()
                shot("03_new_songs")

                // A New file can be played to try it, without adding it.
                a.screen().list().row("Paper Planes").performClick()
                waitFor("trying a new file") { vm(a).player.state.value.title == "Paper Planes" }
                assertEquals(true, catalog.allSongs.none { it.title == "Paper Planes" })

                // ✓ adds to All songs only.
                for (title in listOf("Morning Run", "Canción de la noche")) {
                    a.screen().list().row(title).findViewById<View>(R.id.action2).performClick()
                    waitFor("mark $title") { catalog.allSongs.any { it.title == title } }
                }
                // + opens the playlist picker; picking a playlist marks the song and adds it.
                a.screen().list().row("Slow Tide").findViewById<View>(R.id.action1).performClick()
                idle()
                val picker = a.screen().sheet("playlist-picker")
                waitFor("playlist picker") { picker.requireView().findViewById<RecyclerView>(R.id.list).adapter!!.itemCount == 4 }
                shot("04_playlist_picker")
                picker.requireView().findViewById<RecyclerView>(R.id.list).row("Road trip").performClick()
                waitFor("add to Road trip") { catalog.playlists.first { it.name == "Road trip" }.songCount == 1 }
                assertEquals(listOf("Slow Tide", "Canción de la noche", "Morning Run"), catalog.allSongs.map { it.title })
                shot("05_new_after_marking")

                a.tab(R.id.tab_all_songs)
                shot("06_all_songs")
                SongActions.deleteFromLibrary(a.screen(), vm(a), catalog.allSongs.first { it.title == "Morning Run" }.id)
                shot("08_delete_confirmation")
                latestAlert().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                waitFor("unmark") { catalog.allSongs.none { it.title == "Morning Run" } }
                assertEquals(true, catalog.newSongs.any { it.title == "Morning Run" })

                // Search ignores accents and case.
                a.screen().requireView().findViewById<EditText>(R.id.input).setText("CANCION")
                waitFor("search") { a.screen().list().adapter!!.itemCount == 1 }
                shot("09_all_songs_search")
                a.screen().requireView().findViewById<EditText>(R.id.input).setText("")

                a.tab(R.id.tab_playlists)
                shot("10_playlists")
                a.screen().requireView().findViewById<View>(R.id.fab).performClick()
                idle()
                a.clearSnackbars()
                shot("10b_new_playlist_kind")
                latestAlert().listView.let { it.performItemClick(it, 0, 0) }
                idle()
                latestAlert().findViewById<EditText>(R.id.name)!!.setText("Focus")
                shot("11_new_playlist_dialog")
                latestAlert().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                waitFor("create Focus") { catalog.playlists.any { it.name == "Focus" } }

                a.screen().list().row("Road trip").performClick()
                waitFor("detail") { a.screen().javaClass.simpleName == "PlaylistFragment" }
                shot("12_playlist_detail")
                a.screen().requireView().findViewById<View>(R.id.headerButton).performClick()
                idle()
                val songPicker = a.screen().sheet("song-picker")
                val pickerList = songPicker.requireView().findViewById<RecyclerView>(R.id.list)
                waitFor("song picker") { pickerList.adapter!!.itemCount == 5 }
                pickerList.row("Canción de la noche").performClick()
                pickerList.row("Night Drive").performClick()
                waitFor("selection") { songPicker.requireView().findViewById<android.widget.Button>(R.id.confirm).isEnabled }
                shot("13_song_picker")
                songPicker.requireView().findViewById<View>(R.id.confirm).performClick()
                val roadTrip = catalog.playlists.first { it.name == "Road trip" }.id
                waitFor("add two") { catalog.playlistSongs(roadTrip).size == 3 }
                assertEquals(listOf("Slow Tide", "Canción de la noche", "Night Drive"), catalog.playlistSongs(roadTrip).map { it.title })
                shot("14_playlist_detail_filled")

                // Back returns to the Playlists tab.
                a.onBackPressedDispatcher.onBackPressed()
                idle()
                assertEquals("PlaylistsFragment", a.screen().javaClass.simpleName)

                // Playback: Play on a playlist starts it; the mini player appears and opens Now playing.
                a.screen().list().row("Road trip").performClick()
                waitFor("detail again") { a.screen().javaClass.simpleName == "PlaylistFragment" }
                a.screen().list().row("Canción de la noche").performClick()
                waitFor("playing") { vm(a).player.state.value.title == "Canción de la noche" }
                a.clearSnackbars()
                assertEquals(true, a.findViewById<View>(R.id.miniPlayer).isShown)
                shot("16_playing_in_playlist")
                a.findViewById<View>(R.id.body).performClick()
                waitFor("player screen") { a.screen().javaClass.simpleName == "PlayerFragment" }
                assertEquals(false, a.findViewById<View>(R.id.miniPlayer).isShown)

                // App volume: hidden until turned on in Settings; then up to 100% while the
                // boost is off, and the slider follows the service.
                val volumeRow = a.screen().requireView().findViewById<View>(R.id.volumeRow)
                assertEquals(false, volumeRow.isShown)
                vm(a).player.setVolumeSlider(true)
                waitFor("volume slider shown") { volumeRow.isShown }
                val volume = a.screen().requireView().findViewById<com.google.android.material.slider.Slider>(R.id.volume)
                assertEquals(100f, volume.valueTo)
                vm(a).player.setVolume(80, save = true)
                waitFor("volume shown") { volume.value == 80f }
                assertEquals("80%", a.screen().requireView().findViewById<TextView>(R.id.volumeLabel).text.toString())
                assertEquals(80, container.settings.value.appVolume)
                shot("17_now_playing")

                // Shuffle is remembered; next follows the queue.
                a.screen().requireView().findViewById<View>(R.id.modeShuffle).performClick()
                idle()
                assertEquals(PlayMode.SHUFFLE, container.settings.value.playMode)

                // Sleep timer: pick 45 minutes; the button then shows the countdown.
                a.screen().requireView().findViewById<View>(R.id.timer).performClick()
                idle()
                shot("18_timer_dialog")
                latestAlert().findViewById<EditText>(R.id.minutes)!!.setText("45")
                latestAlert().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                idle()
                assertEquals(45, container.settings.value.lastTimerMinutes)
                waitFor("timer shown") {
                    a.screen().requireView().findViewById<android.widget.Button>(R.id.timer).text.toString() == "Stops in 45:00"
                }
                shot("19_timer_running")
                a.screen().requireView().findViewById<View>(R.id.playPause).performClick()
                waitFor("paused") { !vm(a).player.state.value.isPlaying }
                waitFor("timer frozen") {
                    a.screen().requireView().findViewById<android.widget.Button>(R.id.timer).text.toString() == "Stops in 45:00 (paused)"
                }
                a.onBackPressedDispatcher.onBackPressed()
                a.onBackPressedDispatcher.onBackPressed()
                idle()
                assertEquals("PlaylistsFragment", a.screen().javaClass.simpleName)

                // Dynamic playlist: All songs minus Road trip, made in the editor.
                runBlocking {
                    val paper = catalog.newSongs.first { it.title == "Paper Planes" }.id
                    container.library.execute(Command.MarkSong(paper, catalog.candidateMeta(paper)!!))
                }
                waitFor("Paper Planes marked") { catalog.allSongs.any { it.title == "Paper Planes" } }
                a.tab(R.id.tab_playlists)
                a.screen().requireView().findViewById<View>(R.id.fab).performClick()
                idle()
                latestAlert().listView.let { it.performItemClick(it, 1, 1) }
                idle()
                waitFor("editor") { a.screen().javaClass.simpleName == "DynamicEditorFragment" }
                val editor = a.screen()
                editor.requireView().findViewById<EditText>(R.id.name).setText("Not on the road")
                editor.requireView().findViewWithTag<View>(SetOperators.DIFFERENCE).performClick()
                for (pick in listOf("All songs", "Road trip")) {
                    editor.requireView().findViewById<View>(R.id.addOperand).performClick()
                    idle()
                    val sheet = editor.sheet("operand-picker")
                    val list = sheet.requireView().findViewById<RecyclerView>(R.id.list)
                    waitFor("operand picker") { list.adapter!!.itemCount > 0 }
                    list.row(pick).performClick()
                    idle()
                }
                assertEquals(true, editor.requireView().findViewById<View>(R.id.save).isEnabled)
                shot("20_dynamic_editor")
                editor.requireView().findViewById<View>(R.id.save).performClick()
                waitFor("dynamic created") { catalog.playlists.any { it.name == "Not on the road" } }
                waitFor("editor closed") { a.screen().javaClass.simpleName == "PlaylistsFragment" }
                val dynamic = catalog.playlists.first { it.name == "Not on the road" }
                assertEquals(PlaylistKind.DYNAMIC, dynamic.kind)
                assertEquals(listOf("Paper Planes"), catalog.playlistSongs(dynamic.id).map { it.title })
                a.clearSnackbars()
                shot("21_playlists_with_dynamic")

                a.screen().list().row("Not on the road").performClick()
                waitFor("dynamic detail") { a.screen().javaClass.simpleName == "PlaylistFragment" }
                assertEquals("Difference of All songs, Road trip", a.screen().requireView().findViewById<android.widget.TextView>(R.id.progress).text.toString())
                shot("22_dynamic_detail")
                a.onBackPressedDispatcher.onBackPressed()
                idle()

                // Road trip can't be deleted while the dynamic playlist uses it.
                PlaylistActions.delete(a.screen(), vm(a), catalog.playlists.first { it.name == "Road trip" }.id)
                idle()
                shot("23_delete_in_use")
                latestAlert().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                idle()
                assertEquals(true, catalog.playlists.any { it.name == "Road trip" })

                // A dynamic playlist made normal keeps the songs it has now.
                PlaylistActions.materialize(a.screen(), vm(a), dynamic.id)
                idle()
                shot("25_make_normal_confirm")
                latestAlert().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                waitFor("made normal") { catalog.playlists.any { it.name == "Not on the road" && it.kind == PlaylistKind.STATIC } }
                val normal = catalog.playlists.single { it.name == "Not on the road" }
                assertEquals(listOf("Paper Planes"), catalog.playlistSongs(normal.id).map { it.title })

                // Play a combination without saving it: it plays, and no playlist is created.
                a.openPlayCombination()
                waitFor("combination editor") { a.screen().javaClass.simpleName == "DynamicEditorFragment" }
                assertEquals(false, a.screen().requireView().findViewById<View>(R.id.nameLayout).isShown)
                shot("26_play_combination")
                val playlistsBefore = catalog.playlists.size
                var playing = false
                val roadTripId = catalog.playlists.first { it.name == "Road trip" }.id
                vm(a).playCombination(Expr.SetOp("union", listOf(Expr.Ref(roadTripId), Expr.Ref(normal.id)))) { playing = true }
                idle()
                assertEquals(true, playing)
                assertEquals(playlistsBefore, catalog.playlists.size)
                a.onBackPressedDispatcher.onBackPressed()
                idle()

                // Settings, opened from the Playlists tab's ⋮ menu: Drive sync is off.
                a.tab(R.id.tab_playlists)
                a.openSettings()
                waitFor("settings screen") { a.screen().javaClass.simpleName == "SettingsFragment" }
                val settings = a.screen().requireView()
                assertEquals(false, settings.findViewById<android.widget.CompoundButton>(R.id.syncSwitch).isChecked)
                assertEquals(false, settings.findViewById<View>(R.id.syncPanel).isShown)
                assertEquals(true, settings.findViewById<android.widget.CompoundButton>(R.id.sliderSwitch).isChecked)
                assertEquals(false, settings.findViewById<android.widget.CompoundButton>(R.id.boostSwitch).isChecked)
                assertEquals("Off", settings.findViewById<TextView>(R.id.normalizationValue).text.toString())
                assertEquals(
                    "Divide by the square root of the number of songs",
                    settings.findViewById<TextView>(R.id.playlistOrderValue).text.toString(),
                )
                shot("24_settings_sync_off")

                // The volume boost lets the app volume go up to 200%.
                settings.findViewById<View>(R.id.boostRow).performClick()
                waitFor("boost on") { vm(a).player.state.value.volumeBoost }
                assertEquals(true, container.settings.value.volumeBoost)
                assertEquals(true, settings.findViewById<android.widget.CompoundButton>(R.id.boostSwitch).isChecked)

                // Volume normalization: a choice of three.
                settings.findViewById<View>(R.id.normalizationRow).performClick()
                idle()
                shot("28_normalization_choice")
                latestAlert().listView.performItemClick(null, 1, 1)
                waitFor("normalization on") { vm(a).player.state.value.normalization == Normalization.LOUDNESS }
                assertEquals(Normalization.LOUDNESS, container.settings.value.normalization)
                assertEquals("Same loudness", settings.findViewById<TextView>(R.id.normalizationValue).text.toString())

                // Turning the slider off hides the boost setting.
                settings.findViewById<View>(R.id.sliderRow).performClick()
                waitFor("slider off") { !vm(a).player.state.value.volumeSlider }
                assertEquals(false, settings.findViewById<View>(R.id.boostRow).isShown)
                a.onBackPressedDispatcher.onBackPressed()
                idle()

                // Last, as the popup stays open: a playlist's ⋮ menu.
                a.screen().list().row("Workout").findViewById<View>(R.id.action1).performClick()
                shot("15_playlist_menu")
            }
        }
    }
}

/** Gets the activity's view model the way fragments do. */
fun vm(activity: MainActivity): MainViewModel =
    androidx.lifecycle.ViewModelProvider(activity, MainViewModel.Factory)[MainViewModel::class.java]
