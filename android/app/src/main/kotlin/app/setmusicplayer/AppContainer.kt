package app.setmusicplayer

import android.app.Application
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.setmusicplayer.data.SettingsFile
import app.setmusicplayer.data.media.CodecLevelReader
import app.setmusicplayer.data.media.LevelReader
import app.setmusicplayer.data.auth.GoogleAuth
import app.setmusicplayer.data.drive.DriveRest
import app.setmusicplayer.data.media.AppAudioWriter
import app.setmusicplayer.sync.AudioSync
import app.setmusicplayer.sync.SyncController
import app.setmusicplayer.sync.SyncEngine
import app.setmusicplayer.sync.SyncStateFile
import app.setmusicplayer.data.media.ContentResolverOpener
import app.setmusicplayer.data.media.MediaObserver
import app.setmusicplayer.data.media.MediaStoreSource
import app.setmusicplayer.playback.SongLevels
import app.setmusicplayer.library.Catalog
import app.setmusicplayer.data.media.CoverReader
import app.setmusicplayer.data.media.RetrieverCoverReader
import app.setmusicplayer.library.Covers
import app.setmusicplayer.library.PlayCounts
import app.setmusicplayer.core.Plays
import app.setmusicplayer.library.FileIndex
import app.setmusicplayer.library.FileOpener
import app.setmusicplayer.library.MediaSource
import app.setmusicplayer.library.LibraryStore
import app.setmusicplayer.library.ScanService
import app.setmusicplayer.ui.player.MediaControllerRemote
import app.setmusicplayer.ui.player.PlayerRemote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** Manual dependency injection: creates and wires every long-lived object once. */
open class AppContainer(
    val app: Application,
    mediaSource: MediaSource = MediaStoreSource(app),
    fileOpener: FileOpener = ContentResolverOpener(app),
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val library = LibraryStore(app.filesDir, scope, deviceName = Build.MODEL ?: "Phone")
    val fileIndex = FileIndex(File(app.filesDir, "files/index.json"))
    val settings = SettingsFile(File(app.filesDir, "settings.json"))
    val scanner = ScanService(mediaSource, fileIndex, fileOpener, scope)

    /** Listens per song, this device's and (through Drive) the others' (SEMANTICS §15). */
    val plays = PlayCounts(File(app.filesDir, "plays.json"))

    /** What the screens show. Null until the library is loaded. */
    val catalog: StateFlow<Catalog?> =
        combine(
            library.view.filterNotNull(),
            fileIndex.entries,
            plays.state,
            settings.flow.map { it.playlistSizeRoot }.distinctUntilChanged(),
        ) { view, files, counts, root ->
            Catalog(view, files, Plays.weights(counts.byDevice(library.deviceId)), root)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, null)

    // --- Drive sync (SYNC.md) ---
    val auth by lazy { GoogleAuth(app) }
    private val deviceName = Build.MODEL ?: "Phone"
    private val syncStateFile = SyncStateFile(File(app.filesDir, "sync/sync.json"))
    private val syncEngine by lazy {
        val drive = DriveRest(auth)
        val audio = AudioSync(drive, { library.view.value }, fileIndex, AppAudioWriter(app)) { scanner.scanAndWait() }
        SyncEngine(drive, library, syncStateFile, deviceName, "android", audio, plays)
    }
    val sync = SyncController(app, settings, library, syncStateFile, plays, scope) { syncEngine }

    /** Each song's measured loudness, for volume normalization (SEMANTICS §14). */
    val levels by lazy { SongLevels(File(app.filesDir, "levels.json"), createLevelReader()) }

    protected open fun createLevelReader(): LevelReader = CodecLevelReader(app)

    /** Creates the screens' connection to the playback service (tests swap in a fake). */
    open fun createPlayerRemote(): PlayerRemote = MediaControllerRemote(app)

    /** Song covers for the screens (read from each song's own file). */
    val covers by lazy { Covers(File(app.filesDir, "covers"), fileIndex, createCoverReader()) }

    protected open fun createCoverReader(): CoverReader = RetrieverCoverReader(app)

    private val mediaObserver = MediaObserver(app) { scanner.requestScan() }

    fun start() {
        library.load()
        sync.start()
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    mediaObserver.register()
                    scanner.requestScan()
                    sync.request()
                }

                override fun onStop(owner: LifecycleOwner) {
                    mediaObserver.unregister()
                    scope.launch { library.flush() }
                }
            },
        )
    }
}
