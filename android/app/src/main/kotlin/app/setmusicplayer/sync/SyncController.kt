package app.setmusicplayer.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.setmusicplayer.App
import app.setmusicplayer.data.SettingsFile
import app.setmusicplayer.data.drive.SignInRequiredException
import app.setmusicplayer.library.LibraryStore
import app.setmusicplayer.library.PlayCounts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What the sync screen shows. */
sealed interface SyncStatus {
    data object Off : SyncStatus

    data object Running : SyncStatus

    /** [lastSuccess] is 0 if no sync has finished yet. */
    data class Idle(val lastSuccess: Long) : SyncStatus

    data class Failed(val reason: String, val lastSuccess: Long) : SyncStatus

    data object NeedsSignIn : SyncStatus

    data object NeedsAppUpdate : SyncStatus
}

/**
 * Turns sync on and off and decides when it runs (SYNC §6): a few seconds after
 * a local change, when the app opens, and every 6 hours, always through
 * WorkManager with a network constraint, so nothing runs while the phone idles.
 */
class SyncController(
    private val context: Context,
    private val settings: SettingsFile,
    private val library: LibraryStore,
    private val stateFile: SyncStateFile,
    private val plays: PlayCounts,
    private val scope: CoroutineScope,
    private val engine: () -> SyncEngine,
) {
    private val _status = MutableStateFlow(initial())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private var pushJob: Job? = null

    private fun initial(): SyncStatus = if (settings.value.syncEnabled) SyncStatus.Idle(settings.value.lastSyncAt) else SyncStatus.Off

    val enabled: Boolean get() = settings.value.syncEnabled

    fun start() {
        scope.launch {
            library.changes.collect {
                if (!enabled) return@collect
                pushJob?.cancel()
                pushJob = scope.launch {
                    delay(PUSH_DELAY_MS)
                    request()
                }
            }
        }
        if (enabled) schedulePeriodic()
    }

    /** After a successful Google sign-in. */
    fun enable() {
        settings.update { it.copy(syncEnabled = true) }
        _status.value = SyncStatus.Idle(settings.value.lastSyncAt)
        schedulePeriodic()
        request()
    }

    /** Stops syncing and forgets Drive on this phone. Local songs, playlists and files stay. */
    fun disable() {
        settings.update { it.copy(syncEnabled = false, lastSyncAt = 0) }
        work().cancelUniqueWork(ONE_OFF)
        work().cancelUniqueWork(PERIODIC)
        stateFile.clear()
        plays.forgetDrive()
        _status.value = SyncStatus.Off
    }

    /** Syncs soon (app opened, "Sync now", after a change). */
    fun request() {
        if (!enabled) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(network())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // KEEP: a sync already queued or running picks up the new change (see [run]).
        work().enqueueUniqueWork(ONE_OFF, ExistingWorkPolicy.KEEP, request)
    }

    private fun schedulePeriodic() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(network()).build()
        work().enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Runs one sync (from [SyncWorker]); true if WorkManager should retry later. */
    suspend fun run(): Boolean {
        if (!enabled) return false
        _status.value = SyncStatus.Running
        return try {
            var outcome: SyncOutcome
            var rounds = 0
            // Changes made during the sync are pushed right away.
            do {
                outcome = engine().sync()
                rounds++
            } while (outcome == SyncOutcome.DONE && library.pendingOps().isNotEmpty() && rounds < 3)
            if (outcome == SyncOutcome.NEEDS_APP_UPDATE) {
                _status.value = SyncStatus.NeedsAppUpdate
            } else {
                settings.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
                _status.value = SyncStatus.Idle(settings.value.lastSyncAt)
            }
            false
        } catch (e: SignInRequiredException) {
            _status.value = SyncStatus.NeedsSignIn
            false
        } catch (e: IOException) {
            _status.value = SyncStatus.Failed(e.message ?: e.javaClass.simpleName, settings.value.lastSyncAt)
            true
        }
    }

    private fun work() = WorkManager.getInstance(context)

    private fun network() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val PUSH_DELAY_MS = 3000L
        private const val ONE_OFF = "sync"
        private const val PERIODIC = "sync-periodic"
    }
}

/** Runs a sync in the background; WorkManager retries it with backoff after network errors. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as App).container
        container.library.view.first { it != null } // loaded at app start
        return if (container.sync.run()) Result.retry() else Result.success()
    }
}
