package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraEngine
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenReconciler
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenTarget
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * What the screen shows of the Filmchen: every manifest, the recording target and, while the target is a new
 * Filmchen, the folder it will get. [recordingInto] is the Filmchen folder of the running recording.
 */
data class FilmchenState(
    val loaded: Boolean = false,
    val all: List<Filmchen> = emptyList(),
    val target: FilmchenTarget = FilmchenTarget(),
    val pendingFolder: String? = null,
    val recordingInto: String? = null,
) {
    /** Not exported and not deleted, most recently changed first: the choices of the chip's sheet. */
    val open: List<Filmchen> get() = all.filter { it.deletedAt == null && it.exportedAt == null }
    val exported: List<Filmchen> get() = all.filter { it.deletedAt == null && it.exportedAt != null }
    val trash: List<Filmchen> get() = all.filter { it.deletedAt != null }

    /** The Filmchen the next clip goes to; null while off or for a new one. */
    val active: Filmchen? get() = if (target.enabled) all.firstOrNull { it.folder == target.folder && it.deletedAt == null } else null

    /** Subfolder for the camera engine, null while off. */
    val videoFolder: String? get() = if (target.enabled) (target.folder ?: pendingFolder)?.let(FilmchenNaming::subfolder) else null
}

/**
 * Filmchen as a recording target: while on, every normal or dual video lands in the folder of the chosen
 * Filmchen (the engine's [CameraAction.SetVideoFolder]) and is added to its manifest once saved. A new
 * Filmchen gets its manifest with its first clip. The target survives an app restart; at [start] the manifests
 * are reconciled with the folders on disk, which also picks up clips of a recording the app did not live to
 * add. Mutations run one at a time on [io]; engine calls stay on [scope]'s (main) dispatcher.
 */
class FilmchenController(
    private val engine: CameraEngine,
    private val store: FilmchenStore,
    private val media: FilmchenMedia,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val _state = MutableStateFlow(FilmchenState())
    val state: StateFlow<FilmchenState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var seenResultSeq = engine.state.value.resultSeq
    private var wasRecording = engine.state.value.isRecording

    fun start() {
        scope.launch {
            engine.state.collect { camera ->
                if (camera.isRecording && !wasRecording) {
                    // The engine read this folder when the recording started.
                    _state.update { it.copy(recordingInto = camera.videoFolder?.let(::folderOf)) }
                }
                wasRecording = camera.isRecording
                if (camera.resultSeq != seenResultSeq) {
                    seenResultSeq = camera.resultSeq
                    val folder = _state.value.recordingInto
                    _state.update { it.copy(recordingInto = null) }
                    val result = camera.lastResult
                    if (folder != null && result is CameraResult.Saved && result.mode == CaptureMode.VIDEO) {
                        mutate { addClip(folder, result.uri) }
                    }
                }
            }
        }
        mutate {
            val stored = store.loadAll()
            // The system trash has deleted their clips by now.
            val expired = FilmchenReconciler.expired(stored, now()).toSet()
            expired.forEach(store::remove)
            val kept = stored.filterNot { it.folder in expired }
            val reconciled = FilmchenReconciler.reconcile(kept, runCatching { media.scan() }.getOrDefault(emptyList()), now())
            reconciled.forEach(store::save)
            val all = merge(kept, reconciled)
            // A target whose Filmchen is gone (deleted, expired) falls back to a new one.
            val target = store.loadTarget()
            val alive = target.folder == null || all.any { it.folder == target.folder && it.deletedAt == null }
            Snapshot(all, if (alive) target else FilmchenTarget(enabled = target.enabled))
        }
    }

    /** Next clips go to [folder]. */
    fun choose(folder: String) = mutate { copy(target = FilmchenTarget(enabled = true, folder = folder)) }

    /** Next clip starts a new Filmchen. */
    fun chooseNew() = mutate { copy(target = FilmchenTarget(enabled = true)) }

    /** Videos are saved normally again; the chosen Filmchen stays preselected for the next time. */
    fun turnOff() = mutate { copy(target = target.copy(enabled = false)) }

    /** [name] blank goes back to the date name. */
    fun rename(folder: String, name: String) = edit(folder) { it.copy(customName = name.trim().ifEmpty { null }) }

    /** Into the trash: the clips go to the system trash, the Filmchen stays restorable for 30 days. */
    fun delete(folder: String) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        media.setTrashed(filmchen.clips.map { it.uri }, trashed = true)
        val deleted = filmchen.copy(deletedAt = now(), updatedAt = now())
        store.save(deleted)
        copy(all = merge(all, listOf(deleted)), target = if (target.folder == folder) FilmchenTarget(target.enabled) else target)
    }

    /** Out of the trash, with the clips the system trash still holds. */
    fun restore(folder: String) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        media.setTrashed(filmchen.clips.map { it.uri }, trashed = false)
        val restored = filmchen.copy(deletedAt = null, updatedAt = now())
        store.save(restored)
        copy(all = merge(all, listOf(restored)))
    }

    /** The Filmchen a saved clip belongs to, e.g. for the thumbnail of the last capture. */
    fun filmchenOf(uri: String): Filmchen? = _state.value.all.firstOrNull { f -> f.deletedAt == null && f.clips.any { it.uri == uri } }

    private fun edit(folder: String, change: (Filmchen) -> Filmchen) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        val changed = change(filmchen).copy(updatedAt = now())
        store.save(changed)
        copy(all = merge(all, listOf(changed)))
    }

    /** The saved clip joins its Filmchen, a new one gets its manifest now; the folder on disk fills the rest. */
    private suspend fun Snapshot.addClip(folder: String, uri: String): Snapshot {
        val scanned = runCatching { media.scan() }.getOrDefault(emptyList()).filter { it.folder == folder }
        val clips = if (scanned.any { it.uri == uri }) scanned else scanned + ScannedClip(uri, folder, now(), 0)
        val changed = FilmchenReconciler.reconcile(all, clips, now())
        changed.forEach(store::save)
        val next = merge(all, changed)
        // The new Filmchen now exists: keep recording into it.
        val adopted = if (target.enabled && target.folder == null && _state.value.pendingFolder == folder) target.copy(folder = folder) else target
        return copy(all = next, target = adopted)
    }

    private data class Snapshot(val all: List<Filmchen>, val target: FilmchenTarget)

    /**
     * Runs [change] after the earlier ones, then saves the target, publishes the state and points the engine at
     * the target's folder.
     */
    private fun mutate(change: suspend Snapshot.() -> Snapshot) {
        scope.launch {
            val next = mutex.withLock {
                withContext(io) {
                    val current = _state.value
                    val changed = Snapshot(current.all, current.target).change()
                    if (changed.target != current.target) store.saveTarget(changed.target)
                    changed
                }
            }
            val pending = if (next.target.enabled && next.target.folder == null) pendingFolder(next.all) else null
            _state.update {
                it.copy(loaded = true, all = next.all.sortedByDescending(Filmchen::updatedAt), target = next.target, pendingFolder = pending)
            }
            engine.dispatch(CameraAction.SetVideoFolder(_state.value.videoFolder))
        }
    }

    private fun pendingFolder(all: List<Filmchen>): String =
        FilmchenNaming.newFolder(Instant.ofEpochMilli(now()).atZone(zone).toLocalDate(), all.map { it.folder }.toSet()).first

    private fun folderOf(subfolder: String): String = subfolder.substringAfterLast('/')

    private fun merge(all: List<Filmchen>, changed: List<Filmchen>): List<Filmchen> {
        val byFolder = changed.associateBy { it.folder }
        return all.map { byFolder[it.folder] ?: it } + changed.filter { c -> all.none { it.folder == c.folder } }
    }
}
