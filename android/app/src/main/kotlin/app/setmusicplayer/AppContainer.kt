package app.setmusicplayer

import android.app.Application
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.setmusicplayer.data.SettingsFile
import app.setmusicplayer.data.media.ContentResolverOpener
import app.setmusicplayer.data.media.MediaObserver
import app.setmusicplayer.data.media.MediaStoreSource
import app.setmusicplayer.library.Catalog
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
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

    /** What the screens show. Null until the library is loaded. */
    val catalog: StateFlow<Catalog?> =
        combine(library.view.filterNotNull(), fileIndex.entries) { view, files -> Catalog(view, files) }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, null)

    /** Creates the screens' connection to the playback service (tests swap in a fake). */
    open fun createPlayerRemote(): PlayerRemote = MediaControllerRemote(app)

    private val mediaObserver = MediaObserver(app) { scanner.requestScan() }

    fun start() {
        library.load()
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    mediaObserver.register()
                    scanner.requestScan()
                }

                override fun onStop(owner: LifecycleOwner) {
                    mediaObserver.unregister()
                    scope.launch { library.flush() }
                }
            },
        )
    }
}
