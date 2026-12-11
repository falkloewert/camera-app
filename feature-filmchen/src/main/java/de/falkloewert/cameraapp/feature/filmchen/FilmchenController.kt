package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraEngine
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenReconciler
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenTarget
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
 * Filmchen, the folder it will get. [recordingInto] is the Filmchen folder of the running recording. [scanned]:
 * the start's reconcile with the folders is done (the editor waits for it, so it never edits a stale manifest).
 */
data class FilmchenState(
    val loaded: Boolean = false,
    val scanned: Boolean = false,
    val all: List<Filmchen> = emptyList(),
    val target: FilmchenTarget = FilmchenTarget(),
    val pendingFolder: String? = null,
    val recordingInto: String? = null,
) {
    /** Not deleted and not [Filmchen.finished], most recently changed first. */
    val open: List<Filmchen> get() = all.filter { it.deletedAt == null && !it.finished }
    val finished: List<Filmchen> get() = all.filter { it.finished }

    /** The chip sheet's choices: the open ones and the target, also when that one is finished. */
    val choices: List<Filmchen> get() = all.filter { it.deletedAt == null && (!it.finished || it.folder == active?.folder) }
    val trash: List<Filmchen> get() = all.filter { it.deletedAt != null }

    /** The Filmchen the next clip goes to; null while off or for a new one. */
    val active: Filmchen? get() = if (target.enabled) all.firstOrNull { it.folder == target.folder && it.deletedAt == null } else null

    /** Subfolder for the camera engine, null while off. */
    val captureFolder: String? get() = if (target.enabled) (target.folder ?: pendingFolder)?.let(FilmchenNaming::subfolder) else null
}

/**
 * Filmchen as a capture target: while on, every photo (also dual) and recording (video, dual, slow motion, time lapse)
 * lands in the folder of the chosen Filmchen (the engine's [CameraAction.SetCaptureFolder]; photos under Pictures,
 * recordings under Movies) and is added to its manifest once saved. A new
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
                // The engine reads the folder when a recording starts, in every video mode.
                if (camera.isRecording && !wasRecording) {
                    val folder = camera.captureFolder?.let(::folderOf)
                    _state.update { it.copy(recordingInto = folder) }
                }
                if (!camera.isRecording && wasRecording) _state.update { it.copy(recordingInto = null) }
                // A photo or the end of a recording, saved into the folder the engine had when it began.
                val result = camera.lastResult
                val subfolder = (result as? CameraResult.Saved)?.subfolder
                if (camera.resultSeq != seenResultSeq && result is CameraResult.Saved && subfolder != null) {
                    mutate { addClip(folderOf(subfolder), result.uri, photo = result.mode == CaptureMode.PHOTO) }
                }
                wasRecording = camera.isRecording
                seenResultSeq = camera.resultSeq
            }
        }
        // Target and manifests first, so the chip and the camera's folder are right before the slow scan.
        mutate {
            val stored = store.loadAll()
            // The system trash has deleted their clips by now.
            val expired = FilmchenReconciler.expired(stored, now()).toSet()
            expired.forEach(store::remove)
            val all = stored.filterNot { it.folder in expired }
            // Gallery videos keep a persisted read grant; give back the ones no Filmchen uses any more.
            val stillUsed = all.flatMapTo(HashSet()) { it.allUris }
            val released = stored.filter { it.folder in expired }.flatMap { f -> (f.clips + f.removed.map { it.piece }).filter { it.imported } }
                .map { it.uri }.filter { it !in stillUsed }.distinct()
            if (released.isNotEmpty()) runCatching { media.releaseAccess(released) }
            // A target whose Filmchen is gone (deleted, expired) falls back to a new one.
            val target = store.loadTarget()
            val alive = target.folder == null || all.any { it.folder == target.folder && it.deletedAt == null }
            Snapshot(all, if (alive) target else FilmchenTarget(enabled = target.enabled))
        }
        mutate {
            val reconciled = FilmchenReconciler.reconcile(all, scanOrEmpty(), now())
            // A failed save (full disk) still opens the editor on the loaded state; the next start saves again.
            runCatching { reconciled.forEach(store::save) }.onFailure { Log.w(TAG, "Filmchen reconcile not saved: ${it.javaClass.simpleName}") }
            // The app died before it added the first clip of a new Filmchen: that Filmchen is the target.
            val pending = _state.value.pendingFolder
            val adopt = target.enabled && target.folder == null && reconciled.any { it.folder == pending && all.none { f -> f.folder == pending } }
            copy(all = merge(all, reconciled), target = if (adopt) target.copy(folder = pending) else target, scanned = true)
        }
    }

    /**
     * The editor's save: [next] replaces the Filmchen only if it still is [expected] (ignoring updatedAt), else
     * [onConflict] gets the current state (null = gone) on [scope] and nothing is written; the editor then
     * reloads. Editor saves queue up in order, so a conflict means a change from outside (a reconcile, another
     * screen) or an earlier save that failed. The exports stay as they are now: the editor does not own them.
     */
    fun replace(expected: Filmchen, next: Filmchen, onConflict: (Filmchen?) -> Unit) = mutate {
        val current = all.firstOrNull { it.folder == expected.folder }
        if (current == null || !current.sameContent(expected) || next.folder != expected.folder) {
            scope.launch { onConflict(current) }
            return@mutate this
        }
        if (current.sameContent(next)) return@mutate this
        val saved = next.copy(updatedAt = now(), film = current.film, cuts = current.cuts)
        store.save(saved)
        copy(all = merge(all, listOf(saved)))
    }

    /**
     * A finished export of [folder]: [record] replaces the last one of its kind (the exporter has trashed those
     * files). Kept also for a Filmchen in the trash, its film stays in the gallery. [onSaved] runs once it is on
     * disk, or when there is no such Filmchen any more; not when saving failed (it is tried again at the next start).
     */
    fun recordExport(folder: String, cuts: Boolean, record: ExportRecord, onSaved: () -> Unit = {}) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder }
        if (filmchen == null) {
            onSaved()
            return@mutate this
        }
        val exported = if (cuts) filmchen.copy(cuts = record) else filmchen.copy(film = record)
        store.save(exported)
        onSaved()
        copy(all = merge(all, listOf(exported)))
    }

    /** Next clips go to [folder]. */
    fun choose(folder: String) = mutate { copy(target = FilmchenTarget(enabled = true, folder = folder)) }

    /** Next clip starts a new Filmchen. */
    fun chooseNew() = mutate { copy(target = FilmchenTarget(enabled = true)) }

    /** Videos are saved normally again; the chosen Filmchen stays preselected for the next time. */
    fun turnOff() = mutate { copy(target = target.copy(enabled = false)) }

    /**
     * [name] blank goes back to the date name, a name another one has gets "(2)". Keeps its place in the lists, which
     * follow clips, delete and restore.
     */
    fun rename(folder: String, name: String) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        val renamed = filmchen.copy(customName = name.trim().ifEmpty { null }?.let { freeName(it, folder) })
        store.save(renamed)
        copy(all = merge(all, listOf(renamed)))
    }

    /**
     * Into the trash: the clips go to the system trash, the Filmchen stays restorable for 30 days. [onFailed] runs on
     * [scope] when nothing was changed because the media store did not answer (the user should try again).
     */
    fun delete(folder: String, onFailed: () -> Unit = {}) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        // ponytail: a clip the system refuses to trash (not ours after a reinstall) stays in the gallery and comes
        // back as a Filmchen once the manifest expires; show the count once that happens in practice.
        try {
            val clips = ownClipsHere(filmchen)
            // The target first: if it cannot be saved nothing else changed; once the clips are in the trash, a target
            // still pointing here would save the manifest as open again with the next clip.
            val nextTarget = if (target.folder == folder) FilmchenTarget(target.enabled) else target
            if (nextTarget != target) store.saveTarget(nextTarget)
            val deleted = filmchen.copy(deletedAt = now(), updatedAt = now())
            trashAndSave(deleted, clips, trashed = true)
            copy(all = merge(all, listOf(deleted)), target = nextTarget)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen delete failed: ${e.javaClass.simpleName}")
            // The target may already be on disk: put the old one back, else a restart records into a new Filmchen.
            if (target.folder == folder) withContext(NonCancellable) {
                try {
                    store.saveTarget(target)
                } catch (undo: Exception) {
                    Log.w(TAG, "Filmchen target not undone: ${undo.javaClass.simpleName}")
                }
            }
            scope.launch { onFailed() }
            this
        }
    }

    /** Out of the trash, with the clips the system trash still holds; a name taken meanwhile gets "(2)". [onFailed] as for [delete]. */
    fun restore(folder: String, onFailed: () -> Unit = {}) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        try {
            val clips = ownClipsHere(filmchen)
            val restored = filmchen.copy(customName = filmchen.customName?.let { freeName(it, folder) }, deletedAt = null, updatedAt = now())
            trashAndSave(restored, clips, trashed = false)
            copy(all = merge(all, listOf(restored)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen restore failed: ${e.javaClass.simpleName}")
            scope.launch { onFailed() }
            this
        }
    }

    /**
     * Moves [clips] into ([trashed]) or out of the system trash, then saves [next]. If either fails, also midway through
     * the clips, the manifest keeps its old state, so the clips go back to where the manifest says they are (else
     * Android would empty the trash for a Filmchen that counts as open), and the failure goes on.
     */
    private suspend fun trashAndSave(next: Filmchen, clips: List<String>, trashed: Boolean) {
        try {
            val moved = media.setTrashed(clips, trashed)
            // A clip the system keeps in the trash would be emptied in 30 days while the Filmchen counts as open.
            check(trashed || moved == clips.size) { "clip stayed in the trash" }
            store.save(next)
        } catch (e: Exception) {
            withContext(NonCancellable) {
                try {
                    media.setTrashed(clips, !trashed)
                } catch (undo: Exception) {
                    Log.w(TAG, "Filmchen trash not undone: ${undo.javaClass.simpleName}")
                }
            }
            throw e
        }
    }

    /**
     * What delete and restore may move in and out of the system trash: the own recordings that lie in this Filmchen's
     * folder. A clip moved to the album whose manifest save failed or got lost is still listed as own, but belongs to
     * the gallery now. Trashed clips count, they stay in their folder.
     */
    private suspend fun ownClipsHere(filmchen: Filmchen): List<String> {
        val here = media.clipsIn(filmchen.folder)
        return filmchen.ownRecordings.filter { it in here }
    }

    /**
     * "In Galerie": the own recording at [uri] moves from the Filmchen folder into the normal album (same URI) and
     * counts as gallery media afterwards ([Filmchen.inGallery]), so deleting the Filmchen leaves it alone. [onDone]
     * gets the result on [scope]: [GalleryMove.Done] with the saved Filmchen, [GalleryMove.Failed] if nothing happened
     * (no such own clip, or the system refused), [GalleryMove.NotSaved] if the file moved but the manifest did not
     * save (the user taps again). Runs
     * in line with the editor's saves; the editor starts over from the result, as there is no way back for the file.
     */
    fun moveToGallery(folder: String, uri: String, onDone: (GalleryMove) -> Unit) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder && it.deletedAt == null }
        val piece = filmchen?.let { f -> (f.clips + f.removed.map { it.piece }).firstOrNull { it.uri == uri } }
        // Still in its Filmchen folder = an own recording; gallery media and moved clips are not.
        val moved = filmchen != null && piece != null && !piece.imported && try {
            media.moveToAlbum(uri, piece.photo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen move failed: ${e.javaClass.simpleName}")
            false
        }
        if (filmchen == null || !moved) {
            scope.launch { onDone(GalleryMove.Failed) }
            return@mutate this
        }
        val next = filmchen.inGallery(uri).copy(updatedAt = now())
        try {
            store.save(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The file is in the album already; the manifest still lists it as own, which delete() tolerates. Trying
            // again moves it onto itself and saves anew.
            Log.w(TAG, "Filmchen move not saved: ${e.javaClass.simpleName}")
            scope.launch { onDone(GalleryMove.NotSaved) }
            return@mutate this
        }
        scope.launch { onDone(GalleryMove.Done(next)) }
        copy(all = merge(all, listOf(next)))
    }

    /** The Filmchen a saved clip belongs to, e.g. for the thumbnail of the last capture. */
    fun filmchenOf(uri: String): Filmchen? = _state.value.all.firstOrNull { f -> f.deletedAt == null && uri in f.allUris }

    /** The saved clip joins its Filmchen, a new one gets its manifest now; the folder on disk fills the rest. */
    private suspend fun Snapshot.addClip(folder: String, uri: String, photo: Boolean): Snapshot {
        val scanned = scanOrEmpty().filter { it.folder == folder }
        val clips = if (scanned.any { it.uri == uri }) scanned else scanned + ScannedClip(uri, folder, now(), 0, photo)
        val changed = FilmchenReconciler.reconcile(all, clips, now())
        changed.forEach(store::save)
        val next = merge(all, changed)
        // The new Filmchen now exists: keep recording into it.
        val adopted = if (target.enabled && target.folder == null && _state.value.pendingFolder == folder) target.copy(folder = folder) else target
        return copy(all = next, target = adopted)
    }

    /** Without a scan the manifests stay as they are; the next start reconciles again. */
    private suspend fun scanOrEmpty(): List<ScannedClip> = try {
        media.scan()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only the kind: media store messages can name paths.
        Log.w(TAG, "Filmchen scan failed: ${e.javaClass.simpleName}")
        emptyList()
    }

    private data class Snapshot(val all: List<Filmchen>, val target: FilmchenTarget, val scanned: Boolean = false)

    /**
     * Runs [change] after the earlier ones and publishes its result before the next one starts, then points the
     * engine at the target's folder. A failing change (e.g. a full disk) is logged and leaves the state as it was;
     * what it already wrote comes back with the next start's reconcile.
     */
    private fun mutate(change: suspend Snapshot.() -> Snapshot) {
        scope.launch {
            val folder = mutex.withLock {
                val next = try {
                    withContext(io) {
                        val current = _state.value
                        Snapshot(current.all, current.target, current.scanned).change().also {
                            if (it.target != current.target) store.saveTarget(it.target)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Filmchen change failed", e)
                    null
                }
                if (next != null) {
                    val pending = if (next.target.enabled && next.target.folder == null) pendingFolder(next.all) else null
                    _state.update {
                        // The one place pieces get their ids (old manifests, reconciled clips).
                        val all = next.all.map(Filmchen::withIds).sortedByDescending(Filmchen::updatedAt)
                        it.copy(loaded = true, scanned = next.scanned, all = all, target = next.target, pendingFolder = pending)
                    }
                }
                _state.value.captureFolder
            }
            engine.dispatch(CameraAction.SetCaptureFolder(folder))
        }
    }

    private fun pendingFolder(all: List<Filmchen>): String =
        FilmchenNaming.newFolder(Instant.ofEpochMilli(now()).atZone(zone).toLocalDate(), all.map { it.folder }.toSet()).first

    private fun folderOf(subfolder: String): String = subfolder.substringAfterLast('/')

    /** [name], else "[name] (2)", "(3)" …: the first no other open Filmchen has (the gallery ignores case). */
    private fun Snapshot.freeName(name: String, folder: String): String {
        val taken = all.filter { it.folder != folder && it.deletedAt == null }.mapNotNull { it.customName?.lowercase() }.toSet()
        return (sequenceOf(name) + generateSequence(2) { it + 1 }.map { "$name ($it)" }).first { it.lowercase() !in taken }
    }

    private fun merge(all: List<Filmchen>, changed: List<Filmchen>): List<Filmchen> {
        val byFolder = changed.associateBy { it.folder }
        return all.map { byFolder[it.folder] ?: it } + changed.filter { c -> all.none { it.folder == c.folder } }
    }
}

private const val TAG = "Filmchen"

/** How [FilmchenController.moveToGallery] ended. */
sealed interface GalleryMove {
    data class Done(val filmchen: Filmchen) : GalleryMove
    data object Failed : GalleryMove
    data object NotSaved : GalleryMove
}
