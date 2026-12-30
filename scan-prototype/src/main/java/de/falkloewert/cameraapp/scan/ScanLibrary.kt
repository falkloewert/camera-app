package de.falkloewert.cameraapp.scan

import android.content.Context
import android.os.Build
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** Only the visible scan and the visible thumbnails are decoded. Writes survive leaving the activity. */
internal class ScanLibrary(private val context: Context, private val scope: CoroutineScope) {
    private val store = ScanStore(context.contentResolver, context.filesDir)
    private val companionStore = CompanionStore(context.filesDir)
    var entries by mutableStateOf(emptyList<SavedScan>())
        private set
    /** The open scan's point cloud, empty if its file is gone. Null while the gallery is shown. */
    var points by mutableStateOf<List<Point>?>(null)
        private set
    /** Per-point coverage levels from coverage.bin, or null for older scans without it. */
    var coverage by mutableStateOf<ByteArray?>(null)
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
    var companion by mutableStateOf(companionStore.load())
        private set
    var pcOnline by mutableStateOf<ReachableComputer?>(null)
        private set
    var pairingBusy by mutableStateOf(false)
        private set
    var pairingError by mutableStateOf<String?>(null)
        private set
    private var stamp = ""
    private var refresh: Job? = null
    private var probeJob: Job? = null

    fun refresh() {
        companion = companionStore.load()
        probeComputer()
        refresh?.cancel()
        refresh = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.list() } }
            result.onSuccess { found ->
                entries = found
                selected = selected?.let { open -> found.firstOrNull { it.stamp == open.stamp } ?: open }
            }.onFailure { error = R.string.load_failed }
        }
    }

    fun probeComputer() {
        val pc = companion
        if (pc == null) {
            pcOnline = null
            return
        }
        probeJob?.cancel()
        probeJob = scope.launch {
            val reachable = withContext(Dispatchers.IO) { CompanionClient.health(pc, 1500) }
            if (companion == pc) {
                pcOnline = reachable
                if (reachable != null && reachable.computer.name != pc.name) {
                    companion = reachable.computer
                    withContext(Dispatchers.IO) { runCatching { companionStore.save(reachable.computer) } }
                }
            }
        }
    }

    fun pairComputer(uri: PairingUri, onSuccess: () -> Unit) {
        if (pairingBusy) return
        pairingBusy = true
        pairingError = null
        scope.launch {
            val deviceName = Build.MODEL.orEmpty().ifBlank { "Android" }
            val result = withContext(Dispatchers.IO) { CompanionClient.pair(uri, deviceName) }
            result.onSuccess { paired ->
                withContext(Dispatchers.IO) { companionStore.save(paired) }
                companion = paired
                pairingBusy = false
                probeComputer()
                onSuccess()
            }.onFailure { err ->
                pairingBusy = false
                pairingError = err.message ?: context.getString(R.string.pair_failed)
            }
        }
    }

    fun clearPairingError() {
        pairingError = null
    }

    fun removeComputer() {
        val old = companion ?: return
        companion = null
        pcOnline = null
        scope.launch(Dispatchers.IO) {
            companionStore.clear()
            runCatching { CompanionClient.unpair(old) }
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

    fun develop(scan: SavedScan, preset: Preset, remote: ReachableComputer? = null) {
        if (run?.running == true) return
        run = DevelopService.start(
            context = context,
            stamp = scan.stamp,
            preset = if (remote != null) Preset.FULL else preset,
            remoteHost = remote?.host,
            remoteName = remote?.computer?.name,
        )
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
        coverage = null
        selected = entry
        error = 0
        probeComputer()
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { store.loadCoverage(entry.stamp, cloud.size) }
            if (selected?.stamp == entry.stamp) coverage = loaded
        }
    }

    fun saveCapture(cloud: List<Point>, recorder: CaptureRecorder?, durationMs: Long, log: (String) -> Unit) {
        if (busy) {
            recorder?.discard()
            return
        }
        points = cloud
        coverage = null
        busy = true
        stamp = ScanStore.newStamp()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val summary = withContext(Dispatchers.IO) { recorder?.finish(cloud, durationMs, stamp) }
                val loadedCoverage = withContext(Dispatchers.IO) { store.loadCoverage(stamp, cloud.size) }
                coverage = loadedCoverage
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
        coverage = null
        error = 0
        refresh()
    }
}
