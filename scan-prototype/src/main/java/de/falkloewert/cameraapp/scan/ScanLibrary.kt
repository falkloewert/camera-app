package de.falkloewert.cameraapp.scan

import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** Only the visible scan and the visible thumbnails are decoded. Writes survive leaving the activity. */
internal class ScanLibrary(private val store: ScanStore, private val scope: CoroutineScope) {
    var entries by mutableStateOf(emptyList<SavedScan>())
        private set
    var points by mutableStateOf<List<Point>?>(null)
        private set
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
        selected = entry
        points = cloud
        error = 0
    }

    fun save(cloud: List<Point>) {
        if (busy || cloud.isEmpty()) return
        points = cloud
        selected = null
        error = 0
        busy = true
        scope.launch {
            val result = withContext(NonCancellable + Dispatchers.IO) { runCatching { store.save(cloud) } }
            result.onSuccess {
                selected = it
                refresh()
            }.onFailure { error = R.string.save_failed }
            busy = false
        }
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
