package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.MissingClipCause
import de.falkloewert.cameraapp.core.media.filmchen.canReadAllMedia
import de.falkloewert.cameraapp.core.media.filmchen.mediaReadPermissions
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.MissingRestoreResult
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.RenameFilmchenDialog
import de.falkloewert.cameraapp.feature.filmchen.export.ExportJob
import de.falkloewert.cameraapp.feature.filmchen.export.ExportPlan
import de.falkloewert.cameraapp.feature.filmchen.export.FilmchenExporter
import de.falkloewert.cameraapp.feature.filmchen.export.rememberAskingForNotifications
import de.falkloewert.cameraapp.feature.filmchen.message
import de.falkloewert.cameraapp.feature.filmchen.rememberDateText
import java.io.File
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * The mini editor of one Filmchen (#89): preview of the whole film at the playhead, the timeline below, tools at
 * the bottom. Non-destructive and saved after every step through [onSave] (see FilmchenController.replace);
 * [filmchen] is the controller's latest state of it, read when a save conflicts. "Hinzufügen" takes clips from the
 * gallery or goes filming into this Filmchen ([onContinueFilming]); the menu saves the chosen piece's clip as a copy
 * into the gallery ([onSaveToGallery], see FilmchenController.saveToGallery). A tap on the name renames it with the
 * list's dialog ([onRename], #124). It opens with the line at the clip [startAt], if the film has it,
 * and with [startAdding] asks right away what to add.
 *
 * With [single] it edits one gallery video (#389): [filmchen] is its draft, nothing is renamed, the plus offers to make it a project, leaving with
 * changes asks first, and it is saved as a copy (or in the original's place) instead of exported.
 */
@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class) // the preview player and its image output
@Composable
fun FilmchenEditorScreen(
    filmchen: Filmchen,
    name: String,
    onSave: (expected: Filmchen, next: Filmchen, onConflict: (Filmchen?) -> Unit) -> Unit,
    onSaveToGallery: (uri: String, onDone: (saved: Int, of: Int) -> Unit) -> Unit,
    onBack: () -> Unit,
    startAt: String? = null,
    startAdding: Boolean = false,
    onContinueFilming: () -> Unit,
    onExport: () -> Unit,
    onRename: (folder: String, name: String) -> Unit,
    onInspectMissing: suspend (Collection<String>) -> Map<String, MissingClipCause> = { emptyMap() },
    onRelinkMissing: suspend (Filmchen, Collection<String>) -> Map<String, String> = { _, _ -> emptyMap() },
    onRestoreMissing: (uris: List<String>, onDone: (MissingRestoreResult) -> Unit) -> Unit = { _, onDone -> onDone(MissingRestoreResult(emptyList(), emptyList())) },
    onRestoreTrashedClips: (onFailed: () -> Unit, onRestored: (Filmchen) -> Unit) -> Unit = { onFailed, _ -> onFailed() },
    onMediaAccessGranted: () -> Unit = {},
    now: () -> Long = System::currentTimeMillis,
    single: SingleVideo? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val latest by rememberUpdatedState(filmchen)
    val save by rememberUpdatedState(onSave)
    val inspectMissing by rememberUpdatedState(onInspectMissing)
    val relinkMissing by rememberUpdatedState(onRelinkMissing)
    val changedText = stringResource(R.string.filmchen_editor_changed)

    val editor = remember(filmchen.folder) {
        lateinit var self: FilmchenEditorState
        FilmchenEditorState(filmchen) { expected, next ->
            save(expected, next) { current ->
                self.reload(current ?: latest)
                scope.launch { snackbar.showSnackbar(changedText) }
            }
        }.also {
            self = it
            // There is only the one piece to work on.
            if (single != null) it.selectedId = filmchen.clips.firstOrNull()?.id
        }
    }
    fun message(text: String, duration: SnackbarDuration = SnackbarDuration.Short) = snackbar.message(scope, text, duration)

    // What the clip files are; null = missing. Unknown while probing counts as there.
    val media = remember { EditorMedia(context) }
    DisposableEffect(media) { onDispose { media.close() } }
    val infos = remember { mutableStateMapOf<String, ClipInfo?>() }
    val failed = remember { mutableStateListOf<String>() }
    val missingCauses = remember { mutableStateMapOf<String, MissingClipCause>() }
    var restoring by remember { mutableStateOf(false) }
    var askedPermissionOnce by remember { mutableStateOf(false) }
    var canReadMedia by remember { mutableStateOf(context.canReadAllMedia()) }

    // A gallery app that deletes and restores a clip gives it a new URI: take that over (#113). The old URIs leave
    // the probe results, the new ones are probed as any new clip.
    suspend fun relink(targetUris: Collection<String>): Set<String> {
        val moved = relinkMissing(editor.filmchen, targetUris)
        if (moved.isEmpty()) return emptySet()
        editor.settle(editor.filmchen.withUris(moved))
        moved.keys.forEach { infos.remove(it); missingCauses.remove(it) }
        failed.removeAll(moved.keys)
        return moved.keys
    }

    suspend fun reprobe(targetUris: Collection<String>) {
        val unique = targetUris.distinct()
        if (unique.isEmpty()) return
        failed.removeAll(unique.toSet())
        media.invalidate(unique)
        unique.forEach { uri -> infos[uri] = media.info(uri) }
        val stillGone = unique.filter { infos[it] == null } - relink(unique.filter { infos[it] == null })
        unique.filter { it !in stillGone }.forEach { missingCauses.remove(it) }
        if (stillGone.isNotEmpty()) missingCauses.putAll(inspectMissing(stillGone))
    }

    val uris = editor.filmchen.allUris
    LaunchedEffect(uris) {
        val slots = Semaphore(PROBES_AT_ONCE)
        uris.filterNot { it in infos }.forEach { uri -> launch { slots.withPermit { infos[uri] = media.info(uri) } } }
    }
    // Unknown length (a clip saved before the scan saw it): fill it in once, without an undo step.
    LaunchedEffect(infos.toMap()) {
        val known = infos.mapValues { it.value?.durationMs ?: 0L }
        fun fill(p: FilmchenClip) =
            if (p.durationMs == 0L && (known[p.uri] ?: 0L) > 0L) p.copy(durationMs = known.getValue(p.uri)) else p
        val g = editor.filmchen
        val filled = g.copy(clips = g.clips.map(::fill), removed = g.removed.map { it.copy(piece = fill(it.piece)) })
        if (filled != g) editor.settle(filled)
    }
    // Missing: only clips that failed probing or playback (separated from clips still being probed with durationMs == 0).
    val missing = (infos.filterValues { it == null }.keys + failed).toSet()
    LaunchedEffect(missing) {
        if (relink(missing).isNotEmpty()) return@LaunchedEffect
        missingCauses.keys.retainAll(missing)
        val unknown = missing.filterNot { it in missingCauses }
        if (unknown.isNotEmpty()) missingCauses.putAll(inspectMissing(unknown))
    }
    val forReading = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        canReadMedia = context.canReadAllMedia()
        askedPermissionOnce = true
        if (canReadMedia) {
            onMediaAccessGranted()
            scope.launch { reprobe(missing) }
        }
    }

    val f = editor.filmchen
    val readOnly = f.clipsTrashed
    val format = FilmFormat.of(f.format)
        ?: FilmFormat.auto(f.clips.firstOrNull { it.uri !in missing }?.let { infos[it.uri]?.portrait })

    // Timeline scale and position.
    val missingWidth = with(density) { 56.dp.toPx() }
    val halfView = LocalConfiguration.current.screenWidthDp.dp / 2
    // Half the view: the line stands in the middle, so the whole film shows wherever it is (Falk 2026-12-29).
    fun scaleOf(g: Filmchen, pieceId: String? = null): Float = with(density) {
        val room = halfView - FIT_MARGIN
        val least = if (single != null) FIT_LEAST else FIT_LEAST_PROJECT
        fittingScale(
            g.clips.sumOf { it.filmMs }, room.toPx(), least.toPx() / 1000f..FIT_MOST.toPx() / 1000f,
            g.clips.firstOrNull { it.id == pieceId }?.filmMs ?: 0, FIT_PIECE.toPx(),
        )
    }
    val timeline = remember {
        EditorTimelineState(scaleOf(filmchen)).apply {
            if (startAt != null) timeMs = TimelineLayout(filmchen.clips, emptySet(), pxPerMs, 0f).startOf(startAt)
        }
    }
    val lengthsKnown = f.clips.none { it.filmMs == 0L }
    val knownAtFirst = remember { lengthsKnown }
    LaunchedEffect(lengthsKnown) { if (lengthsKnown && !knownAtFirst) timeline.pxPerMs = scaleOf(f) }

    /** Runs [change]; if it gave a piece another tempo the timeline fits again, in the same frame as the new lengths. */
    fun refitting(change: () -> Unit) {
        val before = editor.filmchen.clips.associateBy { it.id }
        change()
        val changed = editor.filmchen.clips.firstOrNull { p -> before[p.id]?.let { it.playbackRate != p.playbackRate || it.speedRange != p.speedRange } == true } ?: return
        timeline.pxPerMs = scaleOf(editor.filmchen, changed.id)
    }

    val committed = remember(f.clips, missing) { TimelineLayout(f.clips, missing, 1f, missingWidth) }
    val shown = remember(timeline.draft?.clips ?: f.clips, missing, timeline.pxPerMs) { TimelineLayout(timeline.draft?.clips ?: f.clips, missing, timeline.pxPerMs, missingWidth) }
    var before by remember { mutableStateOf(committed) }
    // The one place for every edit, also undo and lengths filled in later: the line stays in the selected piece. Known
    // while composing: written a frame later, the timeline flashed at the old time in the new lengths.
    val timeMs = if (before === committed) timeline.timeMs else {
        val pending = timeline.pendingTime
        committed.timeAfter(if (pending != null) committed else before, editor.selectedId, pending ?: timeline.timeMs)
    }
    val viewX = timeline.dragX ?: shown.xOf(timeMs)
    LaunchedEffect(committed) {
        if (before === committed) return@LaunchedEffect
        timeline.timeMs = timeMs
        timeline.pendingTime = null
        before = committed
    }
    val looping = committed.timed(editor.selectedId)

    // Stabilized pieces (#236): made in the background one after the other, not while an export needs the codecs.
    val stabilized = remember {
        StabilizedPreviews(File(context.applicationContext.cacheDir, StabilizedPreviews.FOLDER)) { clip, out, onProgress ->
            checkNotNull(FilmchenExporter.current).renderPreview(clip, out, onProgress)
        }
    }
    val exportJob by remember { FilmchenExporter.current?.job ?: MutableStateFlow(null) }.collectAsState()
    val wanted by rememberUpdatedState(
        if (readOnly || exportJob is ExportJob.Running) emptyList()
        else f.clips.filter { it.stabilize && !it.photo && it.lengthMs > 0 && infos[it.uri] != null && it.uri !in missing },
    )
    val stabilizeFailed = stringResource(R.string.filmchen_editor_stabilize_failed)
    LaunchedEffect(stabilized) {
        stabilized.load()
        snapshotFlow { stabilized.next(wanted, editor.selectedId) }
            .distinctUntilChangedBy { p -> p?.let { Triple(it.uri, it.startMs, it.outMs) } }
            .collectLatest { p ->
                if (p == null) return@collectLatest
                delay(PLAYLIST_SETTLE_MS) // a trim or split in a row restarts it once
                if (!stabilized.make(p, wanted)) message(stabilizeFailed)
            }
    }

    val player = remember { previewPlayer(context) }
    val preview = remember { PreviewState() }
    val stillOutput = preview.syncPlayer(player, timeline, f, committed, { editor.selectedId }, missing, media, failed, stabilized)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val nowRead = context.canReadAllMedia()
        if (nowRead && !canReadMedia) onMediaAccessGranted()
        canReadMedia = nowRead
        // Re-probe missing clips after returning from Google Photos or settings (skipped while our own restore dialog runs).
        if (!restoring && missing.isNotEmpty()) scope.launch { reprobe(missing) }
    }
    // The piece that is switched off and on; not while an export needs the codecs.
    val comparable = editor.selected?.takeIf { !readOnly && !it.photo && it.uri !in missing && exportJob !is ExportJob.Running }?.id
    val (compared, layers) = preview.compareLayers(comparable, f, missing, stabilized, scope)

    fun seekPlayer(t: Long) {
        preview.steppedTo = null
        player.seekFilm(committed, t)
    }

    fun setTime(t: Long) {
        timeline.timeMs = t.coerceIn(0, committed.totalMs)
        seekPlayer(timeline.timeMs)
    }

    // The frames around the line, for ‹ › without a wait.
    val window = remember { FrameWindow(context.applicationContext) }
    LaunchedEffect(window) { window.run() }
    fun placeAt(t: Long): FramePlace? = committed.timedAt(t)?.takeIf { (span, _) -> !span.missing && !span.piece.photo }?.let { (span, offset) ->
        FramePlace.of(span.piece, offset, if (span.piece.stabilize) stabilized.of(span.piece) else null)
    }
    val place = placeAt(timeMs)
    val windowRests = preview.playWanted || exportJob is ExportJob.Running
    LaunchedEffect(place, windowRests) {
        if (place == null || windowRests) return@LaunchedEffect window.rest()
        if (preview.steppedTo != timeMs) {
            // While the line moves the player needs the processor, and every place would be the wrong one a moment later.
            window.rest()
            media.awaitPlayer()
            delay(FRAMES_REST_MS)
        }
        window.follow(place.uri, place.us, committed.timedAt(timeMs)?.first?.let { infos[it.piece.uri]?.frameMs } ?: DEFAULT_FRAME_MS)
    }
    val steppedHere = preview.steppedTo == timeMs && !preview.playing && (!preview.stepArrived || layers.any { it.visible })
    // Past the decoded frames the last one stays until the player has the next.
    val lastStep = remember(place?.uri, steppedHere) { arrayOfNulls<Bitmap>(1) }
    val stepped = if (!steppedHere || place == null) null else {
        window.frames?.takeIf { it.uri == place.uri }?.at(place.us, place.endUs)?.also { lastStep[0] = it } ?: lastStep[0]
    }
    LaunchedEffect(preview.steppedTo) {
        val t = preview.steppedTo ?: return@LaunchedEffect
        if (!preview.stepSought) {
            delay(STEP_REST_MS)
            player.seekFilm(committed, t)
            preview.stepSought = true
        }
        // It buffers from the seek on until it has this very frame; "first frame rendered" may still be about the seek before.
        while (player.playbackState == Player.STATE_BUFFERING) delay(STEP_POLL_MS)
        delay(STEP_POLL_MS * 3) // until its view shows it too
        preview.stepArrived = true
    }

    /** One frame of the clip at the line, at its own rate (30 or 60 fps); missing placeholders and photos step by [FRAME_MS]. */
    fun stepFrame(step: Int) {
        player.pause()
        val now = timeline.timeMs
        val (span, offset) = committed.timedAt(now) ?: return
        if (span.missing) return setTime(now + step * FRAME_MS)
        val byGrid = stepFilmTime(
            spanStartMs = span.startMs,
            speeds = span.speeds,
            pieceFilmMs = span.piece.filmMs,
            offsetMs = offset,
            frameMs = infos[span.piece.uri]?.frameMs ?: DEFAULT_FRAME_MS,
            step = step,
        )
        val byFrames = placeAt(now)?.let { window.frames?.stepFrom(it, span.speeds, span.piece.filmMs, step) }
            ?.let { span.startMs + it }?.takeIf { if (step > 0) it > now else it < now }
        val next = (byFrames ?: byGrid).coerceIn(0, committed.totalMs)
        val there = placeAt(next)
        if (there == null) return setTime(next)
        if (window.frames?.takeIf { it.uri == there.uri }?.at(there.us, there.endUs) != null) {
            timeline.timeMs = next
            preview.stepSought = false
        } else {
            setTime(next)
            preview.stepSought = true
        }
        preview.stepArrived = false
        preview.steppedTo = next
    }

    // The exact frame under a moving handle: a trim handle, or one of the speed range.
    var rangePeekMs by remember { mutableStateOf<Long?>(null) }
    val peekAt = timeline.trim?.let { it.peekUri to it.peekMs } ?: rangePeekMs?.let { ms -> editor.selected?.uri?.to(ms) }
    val peek by produceState<Bitmap?>(null, peekAt?.first, peekAt?.second?.div(PEEK_STEP_MS)) {
        value = peekAt?.let { (uri, ms) -> media.exact(uri, ms, with(density) { 360.dp.roundToPx() }) }
    }

    val importFailed = stringResource(R.string.filmchen_editor_import_failed)
    // One gallery video (#389): changed is what an export would write differently, not a length filled in later.
    val opened = single?.draft?.original
    val changed = remember(f, opened) { opened != null && f.exportKey() != opened.exportKey() }
    var discarding by remember { mutableStateOf(false) }
    BackHandler(enabled = changed) { discarding = true }
    val videoInfo = single?.let { infos[it.draft.source.uri] }
    var saving by remember { mutableStateOf<ExportPlan?>(null) }
    val startSaving = rememberAskingForNotifications { saving?.let { FilmchenExporter.current?.start(it) } }
    fun save(replace: Boolean) {
        val source = single?.draft?.source ?: return
        player.pause()
        val video = editor.filmchen
        val known = infos.toMap()
        scope.launch {
            saving = withContext(Dispatchers.Default) { ExportPlan.ofVideo(video, known, source, replace, FilmchenExporter::encoderSupports) }
            if (saving != null) startSaving()
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked ->
        if (picked.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val clips = picked.mapNotNull { media.import(it, System.currentTimeMillis()) }
            if (clips.size < picked.size) message(importFailed)
            if (clips.isNotEmpty()) {
                val before = committed.totalMs
                editor.apply { FilmchenEdit.add(it, clips) }
                editor.selectedId = null // the line goes to the new ones, play shows them all
                setTime(before)
            }
        }
    }

    val gestures = timeline.gestures(
        editor, player, f, shown, viewX, missing, missingWidth, density, haptic,
        seekPlayer = ::seekPlayer, setTime = ::setTime,
        slide = { from, to -> timeline.slide(scope, from, to) },
    )
    ReorderAutoScroll(timeline.reorder)
    val currentGestures by rememberUpdatedState(gestures)
    val fling = remember(density) {
        // Stops sooner than a list: a list's glide crossed a whole minute of film in one swipe.
        val decay = exponentialDecay<Float>(FLING_FRICTION, absVelocityThreshold = with(density) { FLING_UNTIL.toPx() })
        Fling(scope, decay, with(density) { FLING_FROM.toPx() }, glide = { currentGestures.glide(it) }, end = { currentGestures.panEnd() })
    }

    var sheet by remember { mutableStateOf(if (startAdding) Sheet.ADD else null) }
    var makingProject by remember { mutableStateOf(false) }
    var tempoOpen by remember { mutableStateOf(false) }
    var turnedTempo by remember { mutableStateOf<Double?>(null) } // while its wheel turns
    // A sign on the picture for a few seconds, not a snackbar: that would cover the tool with its ring.
    var stabilizeNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(stabilizeNote) {
        if (stabilizeNote != null) delay(STABILIZE_NOTE_MS)
        stabilizeNote = null
    }
    val keepOne = stringResource(R.string.filmchen_video_keep_one)
    val addFailed = stringResource(R.string.filmchen_editor_import_failed)
    val restoredOne = stringResource(R.string.filmchen_editor_missing_restored_one)
    val restoreCancelled = stringResource(R.string.filmchen_editor_missing_cancelled)
    val missingGoneText = stringResource(R.string.filmchen_editor_missing_gone)
    val clipsRestoreFailed = stringResource(R.string.filmchen_clips_restore_failed)
    val resources = context.resources
    var renaming by remember { mutableStateOf(false) }
    val shownSpan = committed.timedAt(timeMs)
    val stillSpan = committed.timed.firstOrNull { !it.missing && it.piece.id == preview.stillId }
    val stillScale = preview.stillScale(committed, timeMs, shownSpan, stillSpan, media)

    fun kindOf(piece: FilmchenClip): ClipKind? =
        single?.draft?.source?.takeIf { it.uri == piece.uri }?.kind ?: infos[piece.uri]?.kind

    fun stripActions(span: TimelineLayout.Span) = object : SpeedStripActions {
        override fun scrubStart() {
            player.pause()
            player.setScrubbingModeEnabled(true)
        }

        override fun scrub(clipMs: Long) = setTime(span.inside(span.startMs + span.speeds.filmAt(clipMs.toDouble()).roundToLong()))

        override fun scrubEnd() = player.setScrubbingModeEnabled(false)

        override fun peek(clipMs: Long?) {
            if (clipMs != null) player.pause()
            rangePeekMs = clipMs
        }

        // Fading out, a handle still held must not write over an undo.
        override fun range(range: LongRange) {
            if (!tempoOpen || editor.selectedId != span.piece.id) return
            refitting { editor.apply { FilmchenEdit.setSpeedRange(it, span.piece.id, range.first, range.last, span.piece.realTimeRate(infos)) } }
        }
    }

    fun restoreUris(targets: List<String>) {
        if (restoring || targets.isEmpty()) return
        player.pause()
        restoring = true
        onRestoreMissing(targets) { result ->
            scope.launch {
                val unique = targets.distinct()
                reprobe(unique)
                restoring = false
                val back = unique.count { infos[it] != null }
                val msg = when {
                    back == unique.size && unique.size == 1 -> restoredOne
                    back == unique.size -> resources.getQuantityString(R.plurals.filmchen_editor_missing_restored_many, back, back)
                    back > 0 -> resources.getString(R.string.filmchen_editor_missing_restored_some, back, unique.size)
                    unique.all { missingCauses[it] == MissingClipCause.PERMANENTLY_GONE } -> missingGoneText
                    else -> restoreCancelled
                }
                message(msg)
            }
        }
    }

    // A video is only its file: nothing to save while that one cannot be read.
    // A range that came along from the gallery already is an edit to save, though nothing to discard.
    val savable = (changed || f.clips.any { it.speeds.outside != null }) && videoInfo != null

    Scaffold(
        // Before any button or handle sees the touch: they work on a timeline that stands.
        modifier = Modifier.pointerInput(fling) {
            awaitPointerEventScope {
                while (true) {
                    if (awaitPointerEvent(PointerEventPass.Initial).changes.none { it.changedToDownIgnoreConsumed() }) continue
                    fling.touch()
                    timeline.stopSlide()
                }
            }
        },
        topBar = {
            EditorTopBar(
                name = if (single != null) stringResource(R.string.filmchen_video_title) else name,
                format = format,
                readOnly = readOnly,
                editor = editor,
                missing = missing,
                snackbar = snackbar,
                scope = scope,
                onRenameClick = { renaming = true },
                onBack = { if (changed) discarding = true else onBack() },
                onFormat = { sheet = Sheet.FORMAT },
                onExport = {
                    player.pause()
                    if (single != null) save(replace = false) else onExport()
                },
                onSaveToGallery = onSaveToGallery,
                kind = single?.let { it.draft.source.kind ?: videoInfo?.kind },
                captureFps = videoInfo?.captureFps,
                single = single?.let {
                    SingleBar(
                        changed = savable,
                        canReplace = !it.draft.source.inProjectFolder,
                        usedByProject = it.usedByProject,
                        originalFormat = f.format == null,
                        onReplace = { save(replace = true) },
                        onAddToProject = {
                            player.pause()
                            sheet = Sheet.PROJECT
                        },
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Preview(
                player = player,
                layers = {
                    val span = committed.timed.firstOrNull { it.piece.id == compared?.id }
                    layers.forEach { layer ->
                        key(layer.on) {
                            CompareLayerView(
                                layer, player, active = span != null && preview.currentId == span.piece.id, playing = preview.playing, looping = span != null && looping?.piece?.id == span.piece.id,
                                rateAt = { span?.rateAt(it) ?: 1.0 }, moved = { Triple(timeline.timeMs, preview.playlistNo, preview.stepSought) }, fit = compared?.fit == true,
                            )
                        }
                    }
                },
                stillOutput = stillOutput,
                // "Original" is the video's own shape, also 4:3 or 1:1.
                ratio = videoInfo?.takeIf { f.format == null && it.width > 0 && it.height > 0 }
                    ?.let { it.width.toFloat() / it.height } ?: format.ratio,
                fit = shownSpan?.first?.piece?.fit == true,
                stillFit = stillSpan?.piece?.fit == true,
                still = preview.still?.bitmap,
                stillScale = stillScale,
                stepped = stepped,
                peek = peek,
                stabilizing = shownSpan?.first?.piece?.takeIf { p -> wanted.any { it.id == p.id } && stabilized.of(p) == null && stabilized.pending(p) }
                    ?.let { p -> { stabilized.progressOf(p) } },
                note = stabilizeNote,
                missing = shownSpan?.first?.missing == true,
                trashedDaysLeft = if (readOnly) FilmchenLabels.daysLeft(f.clipsTrashedAt ?: 0L, now()).takeIf { it > 0 } else null,
                trashEndsOn = f.clipsTrashedAt?.let(FilmchenLabels::trashEndsOn),
                progress = if (committed.totalMs > 0) timeMs.toFloat() / committed.totalMs else 0f,
                modifier = Modifier.weight(1f),
            )
            // The control row lies on the timeline's top band, the second marks are below the pieces.
            Box(Modifier.fillMaxWidth().height(TIMELINE_HEIGHT)) {
                if (f.clips.isEmpty()) {
                    Row(Modifier.fillMaxSize().padding(top = CONTROLS_HEIGHT, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.filmchen_editor_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(16.dp))
                        if (!readOnly) AddButton(onClick = { sheet = Sheet.ADD })
                    }
                } else {
                    val add = {
                        player.pause()
                        if (single != null) makingProject = true else sheet = Sheet.ADD
                    }
                    // While its tempo is open the chosen piece lies there as a whole: the line runs over it, past the handles.
                    AnimatedContent(
                        targetState = committed.timed(editor.selectedId)?.takeIf { tempoOpen && !it.piece.photo && !it.missing },
                        transitionSpec = { fadeIn(tween(FADE_MS)) togetherWith fadeOut(tween(FADE_MS)) },
                        contentKey = { it != null },
                        label = "timeline",
                    ) { span ->
                        Locked(transition.targetState == EnterExitState.PostExit) {
                            if (span == null) {
                                EditorTimeline(shown, viewX, editor.selectedId, timeline.reorder, media, gestures, fling, onAdd = add, readOnly = readOnly, kindOf = { kindOf(it) })
                            } else {
                                SpeedStrip(
                                    piece = span.piece.asSeen,
                                    tempo = turnedTempo ?: (span.piece.asSeen.playbackRate / span.piece.realTimeRate(infos)),
                                    lineMs = span.speeds.clipAt((timeMs - span.startMs).toDouble().coerceIn(0.0, span.piece.filmMs.toDouble())).toLong(),
                                    media = media,
                                    actions = stripActions(span),
                                )
                            }
                        }
                    }
                }
                if (timeline.reorder == null) {
                    TimeRow(
                        timeMs = timeMs,
                        totalMs = committed.totalMs,
                        playing = preview.playWanted,
                        looping = looping != null,
                        canPlay = committed.totalMs > 0L,
                        canUndo = !readOnly && editor.canUndo,
                        canRedo = !readOnly && editor.canRedo,
                        onPlay = {
                            if (preview.playWanted) {
                                player.pause()
                            } else {
                                val from = looping?.startMs ?: 0
                                val to = looping?.endMs ?: committed.totalMs
                                if (timeline.timeMs < from || timeline.timeMs >= to - 50) setTime(from)
                                else if (preview.steppedTo != null && !preview.stepSought) seekPlayer(timeline.timeMs)
                                player.play()
                            }
                        },
                        onUndo = {
                            tempoOpen = false
                            refitting { editor.undo() }
                        },
                        onRedo = {
                            tempoOpen = false
                            refitting { editor.redo() }
                        },
                        onFrame = { step ->
                            stepFrame(step)
                            editor.followLine(committed, timeline.timeMs)
                        },
                    )
                }
            }
            val selected = editor.selected
            val selectedMissing = selected != null && selected.uri in missing
            LaunchedEffect(selected?.id, selectedMissing, readOnly) {
                if (tempoOpen && (readOnly || selected == null || selected.photo || selectedMissing)) tempoOpen = false
            }
            FadeAway(
                selected?.takeIf { it.photo && !readOnly && !selectedMissing },
                Modifier.clipToBounds(),
                slide = Orientation.Vertical,
            ) { photo ->
                PhotoRow(
                    holdMs = photo.lengthMs,
                    zoom = photo.zoom,
                    onHold = { ms -> editor.apply { FilmchenEdit.setHold(it, photo.id, ms) } },
                    onZoom = { on -> editor.apply { FilmchenEdit.setZoom(it, photo.id, on) } },
                )
            }
            fun causeOf(uri: String) = missingCauses[uri] ?: MissingClipCause.IN_TRASH
            val bar = when {
                readOnly -> EditorBar.Trashed(canRestore = FilmchenLabels.daysLeft(f.clipsTrashedAt ?: 0L, now()) > 0)
                selected != null && selectedMissing -> EditorBar.Missing(
                    piece = selected,
                    cause = causeOf(selected.uri),
                    restorable = f.clips.map { it.uri }.distinct().filter { it in missing && causeOf(it) == MissingClipCause.IN_TRASH },
                )
                tempoOpen && selected != null && !selected.photo -> EditorBar.Tempo(selected)
                else -> EditorBar.Tools(selected)
            }
            EditorBarSlot(bar) { shownBar ->
                when (shownBar) {
                    is EditorBar.Trashed -> TrashedClipsBar(
                        canRestore = shownBar.canRestore,
                        restoring = restoring,
                        onRestoreAll = {
                            if (restoring) return@TrashedClipsBar
                            player.pause()
                            restoring = true
                            onRestoreTrashedClips(
                                {
                                    restoring = false
                                    message(clipsRestoreFailed)
                                },
                                { unlocked ->
                                    editor.reload(unlocked)
                                    scope.launch {
                                        reprobe(unlocked.allUris)
                                        restoring = false
                                    }
                                },
                            )
                        },
                    )
                    is EditorBar.Missing -> MissingClipBar(
                        cause = shownBar.cause,
                        restorableCount = shownBar.restorable.size,
                        restoring = restoring,
                        onRestore = { restoreUris(listOf(shownBar.piece.uri)) },
                        onRestoreAll = { restoreUris(shownBar.restorable) },
                        onGrantPermission = {
                            if (askedPermissionOnce) {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                                )
                            } else {
                                forReading.launch(mediaReadPermissions())
                            }
                        },
                        onRemove = {
                            if (single != null && f.clips.size == 1) message(keepOne)
                            else editor.apply { FilmchenEdit.remove(it, shownBar.piece.id) }
                        },
                    )
                    is EditorBar.Tempo -> TempoScale(
                        piece = shownBar.piece.asSeen,
                        realTimeRate = shownBar.piece.realTimeRate(infos),
                        // Fading out, a wheel still held must not write over an undo.
                        onTempo = { next ->
                            if (tempoOpen && editor.selectedId == shownBar.piece.id) {
                                refitting { editor.apply { FilmchenEdit.setRate(it, shownBar.piece.id, next, shownBar.piece.realTimeRate(infos)) } }
                            }
                        },
                        onTurn = { turnedTempo = it },
                        onBack = { tempoOpen = false },
                    )
                    is EditorBar.Tools -> PieceToolbar(
                        editor = editor,
                        f = f,
                        selected = shownBar.piece,
                        committed = committed,
                        timeline = timeline,
                        player = player,
                        infos = infos,
                        stabilized = stabilized,
                        wanted = wanted,
                        snackbar = snackbar,
                        scope = scope,
                        onTempoOpen = { tempoOpen = true },
                        onStabilizeNote = { stabilizeNote = it },
                        onRemoved = { sheet = Sheet.REMOVED },
                        single = single != null,
                    )
                }
            }
        }
    }

    // The latest state, not the editor's: the dialog shows the name the controller has.
    if (renaming) RenameFilmchenDialog(filmchen, rememberDateText(), onRename, onDismiss = { renaming = false })
    if (discarding) {
        DiscardDialog(
            onDiscard = {
                discarding = false
                onBack()
            },
            onKeep = { discarding = false },
        )
    }
    if (makingProject) {
        MakeProjectDialog(
            onMake = {
                makingProject = false
                single?.onAddToProject?.invoke(null, editor.filmchen, true) { message(addFailed) }
            },
            onDismiss = { makingProject = false },
        )
    }
    when (sheet) {
        Sheet.FORMAT -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            FormatSheet(
                current = FilmFormat.of(f.format),
                auto = FilmFormat.auto(f.clips.firstOrNull { it.uri !in missing }?.let { infos[it.uri]?.portrait }),
                onPick = {
                    editor.apply { g -> FilmchenEdit.setFormat(g, it) }
                    sheet = null
                },
                single = single != null,
            )
        }
        Sheet.PROJECT -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            AddToProjectSheet(single?.projects.orEmpty()) { folder ->
                sheet = null
                single?.onAddToProject?.invoke(folder, editor.filmchen, false) { message(addFailed) }
            }
        }
        Sheet.ADD -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            AddSheet(
                onGallery = {
                    sheet = null
                    player.pause()
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                },
                onCamera = {
                    sheet = null
                    player.pause()
                    onContinueFilming()
                },
            )
        }
        Sheet.REMOVED -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            RemovedSheet(f, missing, media) { id ->
                editor.apply { FilmchenEdit.restore(it, id) }
                if (editor.filmchen.removed.isEmpty()) sheet = null
            }
        }
        null -> Unit
    }
}

private enum class Sheet { FORMAT, ADD, REMOVED, PROJECT }

// The timeline's scale when it opens and after a new tempo: the film fills the way from the line to the view's edge.
private val FIT_MARGIN = 56.dp // with the plus behind the last piece
private val FIT_LEAST = 8.dp // per second: a minute is about a view wide, longer ones run on
private val FIT_LEAST_PROJECT = 24.dp // many pieces, each to be told apart
private val FIT_MOST = 240.dp
private val FIT_PIECE = 48.dp

private const val PEEK_STEP_MS = 40L
private const val PROBES_AT_ONCE = 4
private const val FRAMES_REST_MS = 200L // the line stands: decode the frames around it
private const val STEP_POLL_MS = 30L
private const val STEP_REST_MS = 250L // no further tap on ‹ ›: the player follows
private val FLING_FROM = 1000.dp // per second; placing the line by hand stays well below
private val FLING_UNTIL = 20.dp // per second
private const val FLING_FRICTION = 1.5f
private const val STABILIZE_NOTE_MS = 5_000L
