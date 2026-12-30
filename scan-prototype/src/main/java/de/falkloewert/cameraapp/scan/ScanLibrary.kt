package de.falkloewert.cameraapp.scan

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** Only the visible scan and the visible thumbnails are decoded. Writes survive leaving the activity. */
internal class ScanLibrary(private val context: Context, private val scope: CoroutineScope) {
    private val store = ScanStore(context.contentResolver, context.filesDir)
    var entries by mutableStateOf(emptyList<SavedScan>())
        private set
    /** The open scan's point cloud, empty if its file is gone. Null while the gallery is shown. */
    var points by mutableStateOf<List<Point>?>(null)
        private set
    /** Null until a new scan is saved. */
    var selected by mutableStateOf<SavedScan?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
        private set
    /** The current or last run of [DevelopService]. */
    var run by mutableStateOf<DevelopRun?>(null)
        private set
    private var stamp = ""
    private var refresh: Job? = null

    fun refresh() {
        refresh?.cancel()
        refresh = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.list() } }
            result.onSuccess { found ->
                entries = found
                selected = selected?.let { open -> found.firstOrNull { it.stamp == open.stamp } ?: open }
            }.onFailure { error = R.string.load_failed }
        }
    }

    /** The service works in its own process, so its progress is a small file that is looked at while the app is visible. */
    suspend fun watch() {
        while (true) {
            val now = withContext(Dispatchers.IO) { DevelopRun.read(context) }
            val changed = now?.state != run?.state
            run = now
            if (changed) refresh()
            delay(1000)
        }
    }

    fun develop(scan: SavedScan, preset: Preset) {
        if (run?.running == true) return
        run = DevelopService.start(context, scan.stamp, preset)
    }

    fun cancelRun() = DevelopService.cancel(context)

    suspend fun read(entry: SavedScan): List<Point> = withContext(Dispatchers.IO) {
        entry.cloud?.let { runCatching { store.load(it) }.getOrNull() }.orEmpty()
    }

    suspend fun splats(entry: SavedScan): Result<SplatCloud>? {
        val uri = entry.splats ?: return null
        return withContext(Dispatchers.IO) { runCatching { store.open(uri).use(SplatCloud::read) } }
    }

    fun open(entry: SavedScan, cloud: List<Point>) {
        if (busy) return
        points = cloud
        selected = entry
        error = 0
    }

    fun saveCapture(cloud: List<Point>, recorder: CaptureRecorder?, durationMs: Long, log: (String) -> Unit) {
        if (busy) {
            recorder?.discard()
            return
        }
        points = cloud
        busy = true
        stamp = ScanStore.newStamp()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val summary = withContext(Dispatchers.IO) { recorder?.finish(cloud, durationMs, stamp) }
                log(
                    if (summary != null) {
                        "capturePackage=${summary.dirName} savedFrames=${summary.frameCount} " +
                            "savedRes=${summary.width}x${summary.height}\n"
                    } else {
                        "capturePackage=none savedFrames=0\n"
                    },
                )
                persist(cloud)
            }
        }
    }

    fun retry() {
        val cloud = points ?: return
        if (busy) return
        busy = true
        scope.launch { persist(cloud) }
    }

    /** Same stamp on every try, it ties the point cloud to the photos. */
    private suspend fun persist(cloud: List<Point>) {
        error = 0
        val result = withContext(NonCancellable + Dispatchers.IO) { runCatching { store.save(cloud, stamp) } }
        result.onSuccess {
            selected = it
            refresh()
        }.onFailure { error = R.string.save_failed }
        busy = false
    }

    fun delete(entry: SavedScan) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.delete(entry) } }
            busy = false
            result.onSuccess { close() }.onFailure { error = R.string.delete_failed }
        }
    }

    fun close() {
        if (busy) return
        selected = null
        points = null
        error = 0
        refresh()
    }
}
