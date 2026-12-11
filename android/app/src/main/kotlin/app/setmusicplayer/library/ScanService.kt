package app.setmusicplayer.library

import app.setmusicplayer.core.ByteSource
import app.setmusicplayer.core.Fingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Lists the device's candidate audio files (exclusions already applied). */
fun interface MediaSource {
    /** Null if the app may not read audio files yet. */
    fun query(): List<ScannedFile>?
}

/** Opens a file by its index key for random-access reading. */
interface FileOpener {
    fun <T> open(key: String, block: (ByteSource) -> T): T
}

data class ScanProgress(
    val permissionGranted: Boolean = true,
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

/**
 * Finds audio files and fingerprints new ones (ARCHITECTURE §3.5). Runs on one
 * low-priority background thread, one file at a time; requests made while a
 * scan runs are merged into one follow-up scan.
 */
class ScanService(
    private val source: MediaSource,
    private val index: FileIndex,
    private val opener: FileOpener,
    scope: CoroutineScope,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "scanner")
    }.asCoroutineDispatcher()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val _progress = MutableStateFlow(ScanProgress())
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    init {
        scope.launch(dispatcher) {
            index.load()
            for (request in requests) scanOnce()
        }
    }

    private val requested = AtomicInteger()
    private val completed = MutableStateFlow(0)

    /** Asks for a scan; returns its number, for [awaitScan]. */
    fun requestScan(): Int {
        val n = requested.incrementAndGet()
        requests.trySend(Unit)
        return n
    }

    /**
     * Scans now and waits until every file found has been tried for a fingerprint
     * (the scan barrier, SYNC §4). Returns false if the app may not read audio files.
     */
    suspend fun scanAndWait(): Boolean {
        val n = requestScan()
        completed.first { it >= n }
        return _progress.value.permissionGranted
    }

    private fun scanOnce() {
        val n = requested.get()
        try {
            scanFiles()
        } finally {
            completed.value = n
        }
    }

    private fun scanFiles() {
        val scanned = source.query()
        if (scanned == null) {
            _progress.value = ScanProgress(permissionGranted = false)
            return
        }
        val pending = index.applyScan(scanned)
        _progress.value = ScanProgress(running = pending.isNotEmpty(), done = 0, total = pending.size)
        var lastPublish = System.currentTimeMillis()
        pending.forEachIndexed { i, entry ->
            val songId = try {
                opener.open(entry.key) { Fingerprint.songId(it) }
            } catch (_: Exception) {
                null // vanished or unreadable: retried on the next scan
            }
            if (songId != null) index.setSongId(entry.key, songId)
            val now = System.currentTimeMillis()
            if (now - lastPublish > 1000) {
                index.publish()
                lastPublish = now
            }
            _progress.value = ScanProgress(running = true, done = i + 1, total = pending.size)
        }
        index.publish()
        index.save()
        _progress.value = ScanProgress()
    }
}
