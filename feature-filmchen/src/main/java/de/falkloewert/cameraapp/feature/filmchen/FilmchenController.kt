package de.falkloewert.cameraapp.feature.filmchen

import de.falkloewert.cameraapp.core.camera.CameraAction
import de.falkloewert.cameraapp.core.camera.CameraEngine
import de.falkloewert.cameraapp.core.camera.CameraResult
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.media.filmchen.ExportRecord
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenBackup
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenMedia
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenNaming
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenReconciler
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenStore
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenTarget
import de.falkloewert.cameraapp.core.media.filmchen.MissingClipCause
import de.falkloewert.cameraapp.core.media.filmchen.ScannedClip
import de.falkloewert.cameraapp.core.media.filmchen.clipsUsedBesides
import de.falkloewert.cameraapp.core.media.filmchen.isSameMedium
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
import java.util.concurrent.TimeUnit

/**
 * What the screen shows of the Filmchen: every manifest, the recording target and, while the target is a new
 * Filmchen, the folder it will get. [recordingInto] is the Filmchen folder of the running recording. [scanned]:
 * the start's reconcile with the folders is done (the editor waits for it, so it never edits a stale manifest).
 * [clipsNotTrashed]: folders whose export had "Danach Clips löschen" ticked, but the clips are still there (#118);
 * the list says so and points to the menu. Only kept while the app runs.
 */
data class FilmchenState(
    val loaded: Boolean = false,
    val scanned: Boolean = false,
    val all: List<Filmchen> = emptyList(),
    val target: FilmchenTarget = FilmchenTarget(),
    val pendingFolder: String? = null,
    val recordingInto: String? = null,
    val clipsNotTrashed: Set<String> = emptySet(),
) {
    /** Not deleted and not [Filmchen.finished], most recently changed first. */
    val open: List<Filmchen> get() = all.filter { it.deletedAt == null && !it.finished }
    val finished: List<Filmchen> get() = all.filter { it.finished }

    /** The chip sheet's choices: the open ones and the target, also when that one is finished; never one with trashed clips. */
    val choices: List<Filmchen> get() = all.filter { it.deletedAt == null && !it.clipsTrashed && (!it.finished || it.folder == active?.folder) }
    val trash: List<Filmchen> get() = all.filter { it.deletedAt != null }

    /** The Filmchen the next clip goes to; null while off or for a new one. */
    val active: Filmchen? get() = if (target.enabled) all.firstOrNull { it.folder == target.folder && it.deletedAt == null } else null

    /** The one "an" goes back to (#356): the target's, also while off. Null for a new one or once it is finished or deleted. */
    val last: Filmchen? get() = open.firstOrNull { it.folder == target.folder && !it.clipsTrashed }

    /** Subfolder for the camera engine, null while off. */
    val captureFolder: String? get() = if (target.enabled) (target.folder ?: pendingFolder)?.let(FilmchenNaming::subfolder) else null
}

/** Result of [FilmchenController.restoreMissingClips]: URIs that are back vs URIs that could not be restored. */
data class MissingRestoreResult(val restored: List<String>, val failed: List<String>)

/** Bytes of the own clips: [byFolder] per Filmchen (0 in the trash or with trashed clips), [total] with a clip that several use once. */
data class FilmchenSizes(val byFolder: Map<String, Long> = emptyMap(), val total: Long = 0)

/**
 * Filmchen as a capture target: while on, every photo (also dual) and recording (video, dual, slow motion, time lapse)
 * lands in the folder of the chosen Filmchen (the engine's [CameraAction.SetCaptureFolder]; photos under Pictures,
 * recordings under Movies) and is added to its manifest once saved. A new
 * Filmchen gets its manifest with its first clip. The target survives an app restart; at [start] the manifests
 * are reconciled with the folders on disk, which also picks up clips of a recording the app did not live to
 * add. Mutations run one at a time on [io]; engine calls stay on [scope]'s (main) dispatcher. While
 * [adoptNewFolders] is false (a backup of an earlier install waits to be taken over), the start's reconcile makes no
 * manifest for a folder it has none for: one made from the clips alone would win over the backup's, cuts and all.
 */
class FilmchenController(
    private val engine: CameraEngine,
    private val store: FilmchenStore,
    private val media: FilmchenMedia,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val adoptNewFolders: () -> Boolean = { true },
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
            val released = stored.filter { it.folder in expired }.flatMap { f -> f.pieces.filter { it.imported } }
                .map { it.uri }.filter { it !in stillUsed }.distinct()
            if (released.isNotEmpty()) runCatching { media.releaseAccess(released) }
            // A target whose Filmchen is gone (deleted, expired) falls back to a new one.
            val target = store.loadTarget()
            val alive = target.folder == null || all.any { it.folder == target.folder && it.deletedAt == null && !it.clipsTrashed }
            Snapshot(all, if (alive) target else FilmchenTarget(enabled = target.enabled))
        }
        mutate { reconciledWithDisk() }
    }

    /**
     * The manifests in line with the folders on disk; a failed save (full disk) still opens the editor on the loaded
     * state, the next start saves again. Also after a backup was taken over or turned down, and once the user allowed
     * reading the clips of an earlier install.
     */
    private suspend fun Snapshot.reconciledWithDisk(adoptAll: Boolean = false): Snapshot {
        val known = all.mapTo(HashSet()) { it.folder }
        val adopt = adoptAll || adoptNewFolders()
        val scan = scanOrEmpty()
        val reconciled = FilmchenReconciler.reconcile(all, scan.filter { adopt || it.folder in known }, now(), scan.mapTo(HashSet()) { it.uri })
        runCatching { reconciled.forEach(store::save) }.onFailure { Log.w(TAG, "Filmchen reconcile not saved: ${it.javaClass.simpleName}") }
        // The app died before it added the first clip of a new Filmchen: that Filmchen is the target.
        val pending = _state.value.pendingFolder
        val adoptPending = target.enabled && target.folder == null && reconciled.any { it.folder == pending && all.none { f -> f.folder == pending } }
        return copy(all = merge(all, reconciled), target = if (adoptPending) target.copy(folder = pending) else target, scanned = true)
    }

    /** Looks at the folders again, e.g. once the clips of an earlier install may be read. */
    fun rescan() = mutate { reconciledWithDisk() }

    /**
     * Takes over the Filmchen of [backup] (an earlier install), merged with what this one recorded into the same folders,
     * and its target while this one has none ([FilmchenBackup.mergeInto]), then reconciles with the folders. [onDone]
     * gets on [scope] whether it is saved and in the state (after the reconcile, so the backup file is written from it); nothing is taken over halfway: a failed save puts back what this call overwrote.
     */
    fun importBackup(backup: FilmchenBackup, onDone: (Boolean) -> Unit) = mutate(onDone) {
        val taken = backup.mergeInto(all, target, now())
        val written = ArrayList<String>()
        try {
            taken.filmchen.forEach {
                store.save(it)
                written += it.folder
            }
            // Here, not after the change: a target that cannot be saved must not leave the manifests half taken over.
            taken.target?.takeIf { it != target }?.let(store::saveTarget)
        } catch (e: Exception) {
            // What this call wrote goes back to what was there: the app's own manifest, or none.
            withContext(NonCancellable) {
                written.forEach { folder ->
                    runCatching { all.firstOrNull { it.folder == folder }?.let(store::save) ?: store.remove(folder) }
                }
            }
            throw e
        }
        copy(all = merge(all, taken.filmchen), target = taken.target ?: target).reconciledWithDisk(adoptAll = true)
    }

    /**
     * The editor's save: [next] replaces the Filmchen only if it still is [expected] (ignoring updatedAt), else
     * [onConflict] gets the current state (null = gone) on [scope] and nothing is written; the editor then
     * reloads. Editor saves queue up in order, so a conflict means a change from outside (a reconcile, another
     * screen) or an earlier save that failed. The exports stay as they are now: the editor does not own them.
     */
    fun replace(expected: Filmchen, next: Filmchen, onConflict: (Filmchen?) -> Unit) = mutate {
        val current = all.firstOrNull { it.folder == expected.folder }
        // The editor never changes the name: a rename while it is open (#124) is no conflict and stays.
        val name = current?.customName
        if (current == null || !current.sameContent(expected.copy(customName = name)) || next.folder != expected.folder) {
            scope.launch { onConflict(current) }
            return@mutate this
        }
        if (current.sameContent(next.copy(customName = name))) return@mutate this
        val saved = next.copy(updatedAt = now(), film = current.film, cuts = current.cuts, customName = name)
        try {
            store.save(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The editor shows the cut already: let it reload what is on disk instead of keeping an unsaved state.
            scope.launch { onConflict(current) }
            throw e
        }
        copy(all = merge(all, listOf(saved)))
    }

    /**
     * A finished export of [folder]: [record] replaces the last one of its kind (the exporter has trashed those
     * files). Kept also for a Filmchen in the trash, its film stays in the gallery. [onSaved] runs once it is on
     * disk, or when there is no such Filmchen any more; not when saving failed (it is tried again at the next start).
     * [deleteClips] ("Danach Clips löschen", #118): once the record is saved, the own clips go to the system trash, but
     * only if the Filmchen is not in the trash and still has the content this export was made from. If that fails the
     * record stays and the clips stay where they are (the menu offers it again).
     */
    fun recordExport(
        folder: String,
        cuts: Boolean,
        record: ExportRecord,
        deleteClips: Boolean = false,
        onSaved: () -> Unit = {},
        onFinished: (Boolean) -> Unit = {},
    ) = mutate(done = onFinished) {
        // Never discard a pending export before the start's load finished (a failed load would look like an empty list).
        check(_state.value.loaded) { "controller not loaded yet" }
        val filmchen = all.firstOrNull { it.folder == folder }
        if (filmchen == null) {
            onSaved()
            return@mutate this
        }
        val exported = if (cuts) filmchen.copy(cuts = record) else filmchen.copy(film = record)
        store.save(exported)
        onSaved()
        val recorded = copy(all = merge(all, listOf(exported)))
        if (!deleteClips) return@mutate recorded
        // The tick was not met unless the clips are in the trash afterwards: the list says so (clipsNotTrashed).
        val trashed = try {
            // Ask for system confirmation only when an activity is in the foreground (a background export must never
            // stall the queue waiting for a dialog nobody sees); clips of an earlier install stay for the Done sheet/menu.
            val canAsk = media.canAskConsent()
            // A record saved late (next start) may stand for a film that is gone from the gallery by now.
            val matches = exported.exportKey() == record.content && media.existing(record.uris).size == record.uris.size
            if (matches) recorded.withClipsTrashed(exported, ask = canAsk) else recorded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Clips after export not deleted: ${e.javaClass.simpleName}")
            recorded
        }
        markClipsNotTrashed(folder, trashed.all.none { it.folder == folder && it.clipsTrashed })
        trashed
    }

    /**
     * "Clips löschen, Film behalten" (#118) for a finished Filmchen: its own clips go to the system trash (30 days), the
     * Filmchen stays "Fertig" with [Filmchen.clipsTrashedAt] and is locked. Only if the last export's files are still in the
     * gallery, else [onFailed] gets true (film missing) and nothing moves; false = the media store did not answer.
     */
    fun trashClips(folder: String, onFailed: (filmMissing: Boolean) -> Unit = {}) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        try {
            val export = filmchen.currentExport
            if (export == null || media.existing(export.uris).size < export.uris.size) {
                scope.launch { onFailed(true) }
                return@mutate this
            }
            withClipsTrashed(filmchen).also { markClipsNotTrashed(folder, false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen clips not deleted: ${e.javaClass.simpleName}")
            scope.launch { onFailed(false) }
            this
        }
    }

    /** [folder] is in [FilmchenState.clipsNotTrashed] while [missed]: the tick "Danach Clips löschen" was not met. */
    private fun markClipsNotTrashed(folder: String, missed: Boolean) {
        _state.update { it.copy(clipsNotTrashed = if (missed) it.clipsNotTrashed + folder else it.clipsNotTrashed - folder) }
    }

    /**
     * Takes the clips of [folder] out of the trash again, within the 30 days; the Filmchen is editable again.
     * [onFailed] runs on [scope] if restoring failed; [onRestored] runs on [scope] after the unlocked Filmchen is
     * published, so an open editor can reload silently without a conflict notice (#113).
     */
    fun restoreClips(folder: String, onFailed: () -> Unit = {}, onRestored: (Filmchen) -> Unit = {}) {
        var restoredFilmchen: Filmchen? = null
        mutate(done = { ok -> if (ok) restoredFilmchen?.let(onRestored) }) {
            val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
            val at = filmchen.clipsTrashedAt
            try {
                check(at != null && filmchen.deletedAt == null && now() - at <= TimeUnit.DAYS.toMillis(FilmchenReconciler.TRASH_DAYS.toLong())) { "no clips to restore" }
                val clips = ownClipsHere(filmchen)
                check(clips.isNotEmpty()) { "clips gone" }
                // Without read permission the clips of an earlier install are invisible: restoring only the visible subset
                // would lift the lock while Android empties the rest from the trash in 30 days.
                check(media.canSeeEarlierInstalls() || clips.size == filmchen.ownRecordings.size) { "clips not visible" }
                val restored = filmchen.copy(clipsTrashedAt = null, updatedAt = now())
                trashAndSave(restored, clips, trashed = false)
                markClipsNotTrashed(folder, false)
                restoredFilmchen = restored
                copy(all = merge(all, listOf(restored)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Filmchen clips not restored: ${e.javaClass.simpleName}")
                scope.launch { onFailed() }
                this
            }
        }
    }

    /**
     * Missing clips of [filmchen] that a gallery app put back under a new URI (#113), old URI to new URI; empty if
     * none or the media store does not answer. The editor takes them over itself, without an undo step; every
     * other Filmchen that uses the clip (a duplicate, also one in the trash) gets the new URI here, else deleting one
     * would take the file from the other.
     */
    suspend fun relinkMissing(filmchen: Filmchen, missing: Collection<String>): Map<String, String> {
        if (missing.isEmpty()) return emptyMap()
        val moved = withContext(io) { FilmchenReconciler.relinked(filmchen, scanOrEmpty(), missing.toSet(), _state.value.all) }
        if (moved.isNotEmpty()) mutate {
            val others = all.filter { f -> f.folder != filmchen.folder && f.allUris.any { it in moved } }.map { it.withUris(moved) }
            others.forEach(store::save)
            copy(all = merge(all, others))
        }
        return moved
    }

    /** Explains why each of [uris] is missing in the editor (#113); empty if the media store does not answer. */
    suspend fun inspectMissing(uris: Collection<String>): Map<String, MissingClipCause> = withContext(io) {
        try {
            media.inspectMissing(uris)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen missing inspect failed: ${e.javaClass.simpleName}")
            emptyMap()
        }
    }

    /**
     * Best-effort restore of one or more missing clips from the system trash directly from the editor (#113):
     * unlike [restore] / [restoreClips], clips that succeed stay restored even if another clip in the same request
     * is permanently gone. Never mutates [Filmchen.clipsTrashedAt] (those use [restoreClips]).
     */
    fun restoreMissingClips(uris: List<String>, onDone: (MissingRestoreResult) -> Unit) {
        val unique = uris.distinct()
        if (unique.isEmpty()) {
            scope.launch { onDone(MissingRestoreResult(emptyList(), emptyList())) }
            return
        }
        scope.launch {
            val restored = withContext(io) {
                try {
                    media.setTrashed(unique, trashed = false, ask = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Filmchen missing clips restore failed: ${e.javaClass.simpleName}")
                    emptyList()
                }
            }
            val restoredSet = restored.toSet()
            onDone(MissingRestoreResult(restored = restored, failed = unique.filterNot { it in restoredSet }))
        }
    }

    /**
     * The one place that trashes the clips of a finished Filmchen: own recordings in its folder only (never gallery
     * media, see [ownClipsHere]), not for one in the trash or whose clips are trashed already. A Filmchen without such
     * clips stays as it is. It is no target any more (it is locked). Throws like [trashAndSave]; the manifest is saved
     * before the clips move. [ask] false: clips of an earlier install are not moved, which counts as a failure.
     */
    private suspend fun Snapshot.withClipsTrashed(filmchen: Filmchen, ask: Boolean = true): Snapshot {
        if (!filmchen.finished || filmchen.clipsTrashed) return this
        val clips = clipsToTrash(filmchen)
        if (clips.isEmpty()) return this
        // Save the target before locking & trashing (like delete()): if target.json cannot be saved nothing moved,
        // and if trashing fails afterwards the old target is restored.
        val nextTarget = targetWithout(filmchen.folder)
        if (nextTarget != target) store.saveTarget(nextTarget)
        try {
            val locked = filmchen.copy(clipsTrashedAt = now(), updatedAt = now())
            trashAndSave(locked, clips, trashed = true, previous = filmchen, ask = ask)
            return copy(all = merge(all, listOf(locked)), target = nextTarget)
        } catch (e: Exception) {
            putTargetBack(filmchen.folder)
            throw e
        }
    }

    /** The target once [folder] is locked or gone: it no longer points there, on or off as before. */
    private fun Snapshot.targetWithout(folder: String): FilmchenTarget =
        if (target.folder == folder) FilmchenTarget(target.enabled) else target

    /** A failed lock or delete of [folder] may have saved [targetWithout] already: put the old target back. */
    private suspend fun Snapshot.putTargetBack(folder: String) {
        if (target.folder != folder) return
        withContext(NonCancellable) {
            try {
                store.saveTarget(target)
            } catch (undo: Exception) {
                Log.w(TAG, "Filmchen target not undone: ${undo.javaClass.simpleName}")
            }
        }
    }

    /** What the own clips occupy; empty if the media store does not answer. */
    suspend fun sizes(): FilmchenSizes = withContext(io) {
        val filmchen = _state.value.all
        try {
            val bySize = media.sizes(filmchen.filter { it.deletedAt == null && !it.clipsTrashed }.flatMap { it.ownRecordings }.distinct())
            FilmchenSizes(filmchen.associate { it.folder to it.ownBytes(bySize) }, total = bySize.values.sum())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen sizes failed: ${e.javaClass.simpleName}")
            FilmchenSizes()
        }
    }

    /** Next clips go to [folder]. */
    fun choose(folder: String) = mutate { copy(target = FilmchenTarget(enabled = true, folder = folder)) }

    /** Next clip starts a new Filmchen. */
    fun chooseNew() = mutate { copy(target = FilmchenTarget(enabled = true)) }

    /** On again (#356): with the last one, or a new one if that is finished or gone. Already on, the target stays. */
    fun turnOn() = mutate { if (target.enabled) this else copy(target = FilmchenTarget(enabled = true, folder = _state.value.last?.folder)) }

    /** Captures are saved normally again; the target keeps its folder for [turnOn]. */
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
     * "Duplizieren" (#293): a second Filmchen named [name] ("(2)" if taken) with the same pieces, shelf and format, to
     * work on while the other keeps its state. No export of its own yet, and no copied files: both use the same clips,
     * see [clipsToTrash]. [onDone] gets on [scope] the new one's name, null if it did not work.
     */
    fun duplicate(folder: String, name: String, onDone: (String?) -> Unit = {}) {
        var made: String? = null
        mutate(done = { ok -> onDone(made.takeIf { ok }) }) {
            val original = all.firstOrNull { it.folder == folder && it.deletedAt == null && !it.clipsTrashed } ?: return@mutate this
            val (free, dayIndex) = freeFolder()
            val duplicate = original.copy(
                folder = free,
                createdAt = now(),
                dayIndex = dayIndex,
                customName = freeName(name, free),
                updatedAt = now(),
                film = null,
                cuts = null,
            )
            store.save(duplicate)
            made = duplicate.customName
            copy(all = merge(all, listOf(duplicate)))
        }
    }

    /**
     * "Add to project" of a single video (#389): the pieces of its [draft] go to the end of [folder], or into a new
     * Filmchen (null). The video is only linked, it stays in the gallery. [onDone] gets on [scope] the folder, null if
     * it did not work.
     */
    fun addToProject(folder: String?, draft: Filmchen, onDone: (String?) -> Unit) {
        var into: String? = null
        mutate(done = { ok -> onDone(into.takeIf { ok }) }) {
            val pieces = draft.clips.map { it.copy(addedAt = now()) }
            val changed = if (folder == null) {
                val (free, dayIndex) = freeFolder()
                draft.copy(folder = free, createdAt = now(), dayIndex = dayIndex, clips = pieces, updatedAt = now())
            } else {
                val target = all.firstOrNull { it.folder == folder && it.deletedAt == null && !it.clipsTrashed } ?: return@mutate this
                FilmchenEdit.add(target, pieces).copy(updatedAt = now())
            }
            store.save(changed)
            into = changed.folder
            copy(all = merge(all, listOf(changed)))
        }
    }

    /**
     * Back right after a single video became a new project by [addToProject] (#389): one that is still just the video as
     * in [draft] goes again without a trace. [onKept] runs on [scope] if it is more by now, or could not go.
     */
    fun undoProject(folder: String, draft: Filmchen, onKept: () -> Unit) {
        var kept = false
        mutate(done = { ok -> if (kept || !ok) onKept() }) {
            val made = all.firstOrNull { it.folder == folder } ?: return@mutate this
            kept = made.exportKey() != draft.exportKey() || made.customName != null || made.removed != draft.removed ||
                made.film != null || made.cuts != null || made.deletedAt != null || target.folder == folder
            if (kept) return@mutate this
            store.remove(folder)
            copy(all = all - made)
        }
    }

    /** Name and day index of a new Filmchen: not the folder of a recording or a new one on its way, nor one on disk without a manifest. */
    private suspend fun Snapshot.freeFolder(): Pair<String, Int> {
        val taken = all.map { it.folder } + scanOrEmpty().map { it.folder } + listOfNotNull(_state.value.pendingFolder, _state.value.recordingInto)
        return FilmchenNaming.newFolder(Instant.ofEpochMilli(now()).atZone(zone).toLocalDate(), taken.toSet())
    }

    /**
     * Whether any Filmchen needs [uri] of the gallery, so it must not be replaced: in the film or removed, also of a
     * deleted one, or as an export of its own.
     */
    fun needs(uri: String): Boolean = _state.value.all.any { f ->
        f.allUris.any { isSameMedium(it, uri) } || listOfNotNull(f.film, f.cuts).any { r -> r.uris.any { isSameMedium(it, uri) } }
    }

    /**
     * Into the trash: the clips go to the system trash (except those another Filmchen uses), the Filmchen stays restorable for 30 days. [onFailed] runs on
     * [scope] when nothing was changed because the media store did not answer (the user should try again).
     */
    fun delete(folder: String, onFailed: () -> Unit = {}) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        try {
            // Clips trashed after the export (#118) are in the trash already, deleting leaves them there.
            val clips = if (filmchen.clipsTrashed) emptyList() else clipsToTrash(filmchen)
            // The target first: if it cannot be saved nothing else changed; once the clips are in the trash, a target
            // still pointing here would save the manifest as open again with the next clip.
            val nextTarget = targetWithout(folder)
            if (nextTarget != target) store.saveTarget(nextTarget)
            val deleted = filmchen.copy(deletedAt = now(), updatedAt = now())
            trashAndSave(deleted, clips, trashed = true)
            copy(all = merge(all, listOf(deleted)), target = nextTarget)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Filmchen delete failed: ${e.javaClass.simpleName}")
            // Else a restart records into a new Filmchen.
            putTargetBack(folder)
            scope.launch { onFailed() }
            this
        }
    }

    /** Out of the trash, with the clips the system trash still holds; a name taken meanwhile gets "(2)". [onFailed] as for [delete]. */
    fun restore(folder: String, onFailed: () -> Unit = {}) = mutate {
        val filmchen = all.firstOrNull { it.folder == folder } ?: return@mutate this
        try {
            // Clips trashed after the export (#118) stay in the trash: restoring the Filmchen is not restoring them.
            val clips = if (filmchen.clipsTrashed) emptyList() else ownClipsHere(filmchen)
            // Without the permission the clips of an earlier install are invisible, not gone: restoring now would
            // call the Filmchen open while its clips stay in the trash and are emptied in 30 days.
            check(filmchen.clipsTrashed || media.canSeeEarlierInstalls() || clips.size == filmchen.ownRecordings.size) {
                "clips not visible"
            }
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
     * Android would empty the trash for a Filmchen that counts as open), and the failure goes on. Only what moved goes
     * back (one of an earlier install the user just said no to is not asked about again); after a failure midway,
     * where that is unknown, the own clips. A failed restore never trashes a clip another Filmchen uses (#293).
     */
    private suspend fun Snapshot.trashAndSave(next: Filmchen, clips: List<String>, trashed: Boolean, previous: Filmchen? = null, ask: Boolean = true) {
        var moved: List<String>? = null
        var savedFirst = false
        try {
            // [previous] given (#118, clips trashed after an export): the manifest first. If the process dies in between,
            // the manifest says "Clips gelöscht" and "Clips wiederherstellen" works; the other way round the clips would
            // sit in the trash of a Filmchen that counts as open, and Android empties it in 30 days.
            if (previous != null) {
                store.save(next)
                savedFirst = true
            }
            moved = media.setTrashed(clips, trashed, ask)
            // A clip the system keeps in the trash would be emptied in 30 days while the Filmchen counts as open; one
            // left out of it (the user said no to an earlier install's clips) would come back as a Filmchen of its own.
            check(moved.size == clips.size) { "clip not moved" }
            if (previous == null) store.save(next)
        } catch (e: Exception) {
            withContext(NonCancellable) {
                try {
                    val keep = if (trashed) emptySet() else all.clipsUsedBesides(next.folder)
                    val back = (moved ?: clips).filter { it !in keep }
                    if (back.isNotEmpty()) media.setTrashed(back, !trashed, ask = ask && moved != null)
                } catch (undo: Exception) {
                    Log.w(TAG, "Filmchen trash not undone: ${undo.javaClass.simpleName}")
                }
                if (savedFirst && previous != null) runCatching { store.save(previous) }.onFailure { Log.w(TAG, "Filmchen manifest not undone: ${it.javaClass.simpleName}") }
            }
            throw e
        }
    }

    /**
     * What restore may move out of the system trash: the own recordings that lie in a Filmchen folder (a duplicate's in
     * its original's). A clip that left it (moved to the album by an older version whose manifest save failed, deleted
     * elsewhere) is still listed as own, but is not the Filmchen's to trash. Trashed clips count, they stay in their folder.
     */
    private suspend fun ownClipsHere(filmchen: Filmchen): List<String> {
        val here = media.clipsInFilmchen()
        return filmchen.ownRecordings.filter { it in here }
    }

    /** What may go to the system trash: [ownClipsHere] without those another Filmchen uses, so the last one takes them along (#293). */
    private suspend fun Snapshot.clipsToTrash(filmchen: Filmchen): List<String> =
        ownClipsHere(filmchen) - all.clipsUsedBesides(filmchen.folder)

    /**
     * "In Galerie speichern": copies the own recordings in [folder]'s film, or only the clip at [uri], as new files into
     * the album itself, next to the normal photos and videos (Falk 2026-12-11: one folder, not one per Filmchen). The
     * copies have nothing to do with the Filmchen: deleting it leaves them, its edits do not apply (the whole original). Gallery media is there already
     * and is skipped, as are the pieces in the shelf. Not a change of the Filmchen, so it does not wait behind the
     * editor's saves; [onDone] gets on [scope] how many of how many clips were copied (0 of 0: nothing to copy).
     */
    fun saveToGallery(folder: String, uri: String? = null, onDone: (saved: Int, of: Int) -> Unit) {
        val filmchen = _state.value.all.firstOrNull { it.folder == folder && it.deletedAt == null }
        val clips = filmchen?.clips.orEmpty().filter { !it.imported && (uri == null || it.uri == uri) }.distinctBy { it.uri }
        scope.launch {
            // ponytail: saving again copies again, the media store numbers the names ("(1)"); skip known copies if it bothers.
            val saved = withContext(io) {
                clips.count { clip ->
                    try {
                        media.copyToAlbum(clip.uri, clip.photo)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Filmchen copy failed: ${e.javaClass.simpleName}")
                        false
                    }
                }
            }
            onDone(saved, clips.size)
        }
    }

    /** The Filmchen a saved clip belongs to (the oldest, not its duplicate), e.g. for the thumbnail of the last capture. */
    fun filmchenOf(uri: String): Filmchen? =
        _state.value.all.filter { f -> f.deletedAt == null && uri in f.allUris }.minByOrNull { it.createdAt }

    /** Whether a film shows [uri] of the gallery, so it gets a gap without it. */
    fun shows(uri: String): Boolean = _state.value.all.any { f -> f.deletedAt == null && f.clips.any { isSameMedium(it.uri, uri) } }

    /** The saved clip joins its Filmchen, a new one gets its manifest now; the folder on disk fills the rest. */
    private suspend fun Snapshot.addClip(folder: String, uri: String, photo: Boolean): Snapshot {
        // While a recording runs (this is a photo of it, #195) its unfinished file is in the folder already, with the length
        // it has right now. It joins when it is saved; so does any other video not known yet.
        val before = engine.state.value.isRecording
        val onDisk = scanOrEmpty()
        val found = onDisk.filter { it.folder == folder }
        val known = all.firstOrNull { it.folder == folder }?.allUris.orEmpty()
        val running = before || engine.state.value.isRecording
        val scanned = found.filter { !running || it.photo || it.uri == uri || it.uri in known }
        val clips = if (scanned.any { it.uri == uri }) scanned else scanned + ScannedClip(uri, folder, now(), 0, photo)
        val changed = FilmchenReconciler.reconcile(all, clips, now(), onDisk.mapTo(hashSetOf(uri)) { it.uri })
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
    private fun mutate(done: ((Boolean) -> Unit)? = null, change: suspend Snapshot.() -> Snapshot) {
        scope.launch {
            val folder = mutex.withLock {
                val next = try {
                    withContext(io) {
                        val current = _state.value
                        Snapshot(current.all, current.target, current.scanned).change().also {
                            if (it.target == current.target) return@also
                            // The start's load only writes back what it read: a full disk must not throw the loaded
                            // manifests away, or the folders alone would replace them and their cuts.
                            if (_state.value.loaded) {
                                store.saveTarget(it.target)
                            } else {
                                runCatching { store.saveTarget(it.target) }
                                    .onFailure { e -> Log.w(TAG, "Filmchen target not saved: ${e.javaClass.simpleName}") }
                            }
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
                // After the state is published: whoever waits for the result sees it (and the backup keeper writes from it).
                done?.let { callback -> scope.launch { callback(next != null) } }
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
