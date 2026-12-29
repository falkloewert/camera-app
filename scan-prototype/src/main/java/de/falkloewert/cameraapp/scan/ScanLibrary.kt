package de.falkloewert.cameraapp.scan

import androidx.compose.runtime.*
import android.os.SystemClock
import kotlinx.coroutines.*

/** Only the visible scan and the visible thumbnails are decoded. Writes survive leaving the activity. */
internal class ScanLibrary(private val store: ScanStore, private val scope: CoroutineScope) {
    var entries by mutableStateOf(emptyList<SavedScan>())
        private set
    var points by mutableStateOf<List<Point>?>(null)
        private set
    var model by mutableStateOf<Model?>(null)
        private set
    var progress by mutableIntStateOf(-1)
        private set
    var notice by mutableIntStateOf(0)
        private set
    var captureSummary by mutableStateOf<CapturePackageSummary?>(null)
        private set
    @Volatile private var skip = false
    var selected by mutableStateOf<SavedScan?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
        private set
    private var refresh: Job? = null

    fun refresh() {
        refresh?.cancel()
        refresh = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.list() } }
            result.onSuccess { entries = it }.onFailure { error = R.string.load_failed }
        }
    }

    suspend fun read(entry: SavedScan) = withContext(Dispatchers.IO) {
        runCatching { store.load(entry.uri) }.getOrNull()
    }

    fun open(entry: SavedScan, cloud: List<Point>) {
        if (busy) return
        busy = true
        // Mount the preview immediately while reading the larger model.
        points = cloud
        selected = entry
        error = 0
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.scene(entry.uri) } }
            result.onSuccess { model = it.model }.onFailure { error = R.string.load_failed }
            busy = false
        }
    }

    fun stopTraining() { skip = true }

    fun build(cloud: List<Point>, views: List<Keyframe>, log: (String) -> Unit) {
        if (busy) return
        points = cloud
        skip = false
        busy = true
        progress = 0
        val started = SystemClock.elapsedRealtime()
        val trainer = SplatTrainer()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val fit = withContext(Dispatchers.Default) {
                    runCatching {
                        trainer.train(views) { percent ->
                            if (progress != percent) progress = percent
                            !skip && SystemClock.elapsedRealtime() - started < 60_000
                        }
                    }
                }
                model = fit.getOrNull()
                progress = -1
                val elapsed = SystemClock.elapsedRealtime() - started
                val status = if (fit.isFailure) "error" else trainer.outcome
                log("views=${views.size} fit=$status trainMs=$elapsed splats=${model?.splats?.size ?: 0} " +
                    "before=${trainer.before} after=${trainer.after} coverage=${trainer.coverage}\n")
                if (model == null) notice = when {
                    skip -> R.string.interrupted
                    status == "insufficient" -> R.string.need_views
                    else -> R.string.fallback
                }
                persist(cloud)
            }
        }
    }

    fun saveCapture(
        cloud: List<Point>,
        recorder: CaptureRecorder?,
        durationMs: Long,
        log: (String) -> Unit,
    ) {
        if (busy) {
            recorder?.discard()
            return
        }
        points = cloud
        model = null
        notice = 0
        captureSummary = null
        busy = true
        val stamp = ScanStore.newStamp()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val summary = withContext(Dispatchers.IO) {
                    recorder?.finish(cloud, durationMs, stamp)
                }
                captureSummary = summary
                log(
                    if (summary != null) {
                        "capturePackage=${summary.dirName} savedFrames=${summary.frameCount} " +
                            "savedRes=${summary.width}x${summary.height}\n"
                    } else {
                        "capturePackage=none savedFrames=0\n"
                    },
                )
                persist(cloud, stamp)
            }
        }
    }

    fun retry() {
        val cloud = points ?: return
        if (busy) return
        busy = true
        scope.launch { persist(cloud) }
    }

    private suspend fun persist(cloud: List<Point>, stamp: String = ScanStore.newStamp()) {
        error = 0
        val result = withContext(NonCancellable + Dispatchers.IO) {
            runCatching { store.save(cloud, model, stamp) }
        }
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
        model = null
        notice = 0
        captureSummary = null
        points = null
        error = 0
        refresh()
    }
}
