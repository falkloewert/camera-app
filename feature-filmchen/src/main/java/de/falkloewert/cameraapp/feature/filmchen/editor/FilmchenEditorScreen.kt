package de.falkloewert.cameraapp.feature.filmchen.editor

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.RawResourceDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.image.ImageOutput
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.media.filmchen.MissingClipCause
import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import de.falkloewert.cameraapp.core.media.filmchen.canReadAllMedia
import de.falkloewert.cameraapp.core.media.filmchen.mediaReadPermissions
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.MissingRestoreResult
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.RenameFilmchenDialog
import de.falkloewert.cameraapp.feature.filmchen.export.ExportJob
import de.falkloewert.cameraapp.feature.filmchen.export.ExportPlan
import de.falkloewert.cameraapp.feature.filmchen.export.FilmchenExporter
import de.falkloewert.cameraapp.feature.filmchen.export.Option
import de.falkloewert.cameraapp.feature.filmchen.message
import de.falkloewert.cameraapp.feature.filmchen.rememberDateText
import de.falkloewert.cameraapp.feature.filmchen.rememberSavedText
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.coroutineScope
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The mini editor of one Filmchen (#89): preview of the whole film at the playhead, the timeline below, tools at
 * the bottom. Non-destructive and saved after every step through [onSave] (see FilmchenController.replace);
 * [filmchen] is the controller's latest state of it, read when a save conflicts. "Hinzufügen" takes clips from the
 * gallery or goes filming into this Filmchen ([onContinueFilming]); the menu saves the chosen piece's clip as a copy
 * into the gallery ([onSaveToGallery], see FilmchenController.saveToGallery). A tap on the name renames it with the
 * list's dialog ([onRename], #124).
 */
@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class) // ExoPlayer seek parameters, scrubbing, dynamic scheduling, RawResourceDataSource, PlayerView resize modes
@Composable
fun FilmchenEditorScreen(
    filmchen: Filmchen,
    name: String,
    onSave: (expected: Filmchen, next: Filmchen, onConflict: (Filmchen?) -> Unit) -> Unit,
    onSaveToGallery: (uri: String, onDone: (saved: Int, of: Int) -> Unit) -> Unit,
    onBack: () -> Unit,
    onContinueFilming: () -> Unit,
    onExport: () -> Unit,
    onRename: (folder: String, name: String) -> Unit,
    onInspectMissing: suspend (Collection<String>) -> Map<String, MissingClipCause> = { emptyMap() },
    onRelinkMissing: suspend (Filmchen, Collection<String>) -> Map<String, String> = { _, _ -> emptyMap() },
    onRestoreMissing: (uris: List<String>, onDone: (MissingRestoreResult) -> Unit) -> Unit = { _, onDone -> onDone(MissingRestoreResult(emptyList(), emptyList())) },
    onRestoreTrashedClips: (onFailed: () -> Unit, onRestored: (Filmchen) -> Unit) -> Unit = { onFailed, _ -> onFailed() },
    onMediaAccessGranted: () -> Unit = {},
    now: () -> Long = System::currentTimeMillis,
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
        }.also { self = it }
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
        uris.filterNot { it in infos }.forEach { infos[it] = media.info(it) }
    }
    // Unknown length (a clip saved before the scan saw it): fill it in once, without an undo step.
    LaunchedEffect(infos.toMap()) {
        val known = infos.mapValues { it.value?.durationMs ?: 0L }
        fun fill(p: de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip) =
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

    // Timeline scale and position: the film time at the playhead is the truth, dragX only while panning/trimming.
    val missingWidth = with(density) { 56.dp.toPx() }
    val minScale = with(density) { 1.dp.toPx() } / 1000f
    val maxScale = with(density) { 1.dp.toPx() }
    var pxPerMs by remember { mutableFloatStateOf(with(density) { 24.dp.toPx() } / 1000f) }
    var timeMs by remember { mutableLongStateOf(0L) }
    var dragX by remember { mutableStateOf<Float?>(null) }
    var draft by remember { mutableStateOf<Filmchen?>(null) }
    var trim by remember { mutableStateOf<TrimDrag?>(null) }
    var reorder by remember { mutableStateOf<Reorder?>(null) }
    var snapEdge by remember { mutableStateOf<Float?>(null) }
    // Where the finger has dragged the timeline, before snapping: small moves add up and leave a cut again.
    var panRaw by remember { mutableStateOf<Float?>(null) }

    val committed = remember(f.clips, missing) { TimelineLayout(f.clips, missing, 1f, missingWidth) }
    val shown = remember(draft?.clips ?: f.clips, missing, pxPerMs) { TimelineLayout(draft?.clips ?: f.clips, missing, pxPerMs, missingWidth) }
    val viewX = dragX ?: shown.xOf(timeMs)
    // A time chosen during an edit, applied once the edit is in the layout (else the old length cuts it off).
    var pendingTime by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(committed) {
        pendingTime?.let { timeMs = it }
        pendingTime = null
        if (timeMs > committed.totalMs) timeMs = committed.totalMs
    }

    // Stabilized pieces (#236): made in the background one after the other, not while an export needs the codecs.
    val stabilized = remember {
        StabilizedPreviews(File(context.applicationContext.cacheDir, StabilizedPreviews.FOLDER)) { clip, out, onProgress ->
            checkNotNull(FilmchenExporter.current).renderPreview(clip, out, onProgress)
        }
    }
    val exportJob by remember { FilmchenExporter.current?.job ?: MutableStateFlow(null) }.collectAsState()
    val wanted by rememberUpdatedState(
        if (readOnly || exportJob is ExportJob.Running) emptyList()
        else f.clips.filter { it.stabilizeLevel != null && it.lengthMs > 0 && infos[it.uri] != null && it.uri !in missing },
    )
    val stabilizeFailed = stringResource(R.string.filmchen_editor_stabilize_failed)
    LaunchedEffect(stabilized) {
        stabilized.load()
        snapshotFlow { stabilized.next(wanted, editor.selectedId) }
            .distinctUntilChangedBy { p -> p?.let(StabilizedPreviews::nameOf) }
            .collectLatest { p ->
                if (p == null) return@collectLatest
                delay(PLAYLIST_SETTLE_MS) // a trim or split in a row restarts it once
                if (!stabilized.make(p, wanted)) message(stabilizeFailed)
            }
    }

    // The preview player: every timed piece (playable or missing placeholder) as a 1:1 playlist.
    val missingPlaceholderUri = remember { RawResourceDataSource.buildRawResourceUri(R.raw.missing_placeholder) }
    val player = remember {
        ExoPlayer.Builder(context, PreviewRenderersFactory(context))
            // Dynamic scheduling (default in media3 1.11) sleeps 1 s during a photo or placeholder before a video
            // because ImageRenderer finishes early while the next video's renderers wait in STATE_ENABLED,
            // freezing player.currentPosition in 1 s jumps (androidx/media #3286).
            .experimentalSetDynamicSchedulingEnabled(false)
            .build()
            .apply {
                setSeekParameters(SeekParameters.EXACT)
                // Debug builds log play, seek and dropped frames for the app log file (#140, #139).
                if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) addAnalyticsListener(EventLogger())
            }
    }
    var playing by remember { mutableStateOf(false) }
    var stabilizeOpen by remember { mutableStateOf(false) }
    var compare by remember { mutableStateOf<Compare?>(null) }
    var playlistNo by remember { mutableIntStateOf(0) }
    var currentId by remember { mutableStateOf<String?>(null) }
    // The photo on screen, shown by the editor itself so only the photo zooms, from the moment it appears.
    var still by remember { mutableStateOf<Still?>(null) }
    // Its piece: stays the photo until a video frame replaces it, while the player already counts the next piece.
    var stillId by remember { mutableStateOf<String?>(null) }
    var frameNanos by remember { mutableLongStateOf(0L) }
    // Photos near the playhead, decoded ahead: the player decodes a photo only once its piece has started, the last
    // video frame stood about a second and the photo lost that time.
    val stills = remember { mutableStateMapOf<String, Bitmap>() }
    // The player's own picture, for a photo not decoded ahead yet; it may come a little before its piece starts.
    var delivered by remember { mutableStateOf<Pair<Bitmap, Long>?>(null) }
    val mutedIds = f.clips.filter { it.muted }.map { it.id }.toSet()
    val currentMuted by rememberUpdatedState(mutedIds)
    // Tempo: the player runs at the piece's playback rate; missing placeholders already carry filmMs as their item duration (rate = 1).
    val rates = committed.timed.associate { it.piece.id to it.playbackRate }
    val currentRates by rememberUpdatedState(rates)
    val currentCommitted by rememberUpdatedState(committed)
    val stillOutput = remember {
        val main = Handler(Looper.getMainLooper())
        object : ImageOutput {
            override fun onImageAvailable(presentationTimeUs: Long, bitmap: Bitmap) {
                main.post {
                    // Never leak the 1x1 black placeholder bitmap into an adjacent real photo's still/delivered cache.
                    if (currentCommitted.timed.firstOrNull { it.piece.id == currentId }?.missing == true) return@post
                    delivered = bitmap to System.nanoTime()
                    val s = still
                    if (s == null) still = Still(bitmap, presentationTimeUs / 1000, System.nanoTime())
                    else if (s.bitmap == null) still = s.copy(bitmap = bitmap)
                }
            }

            override fun onDisabled() {}
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                // The zoom runs on its own clock while playing: start it where the player is now.
                if (isPlaying) still = still?.copy(offsetMs = player.currentPosition, shownAtNanos = System.nanoTime())
            }

            override fun onRenderedFirstFrame() {
                still = null // a video frame is on screen
                compare?.leftAt?.let { if (playlistNo > it) compare = null } // the player shows the chosen level itself
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                currentId = mediaItem?.mediaId
                val span = currentCommitted.timed.firstOrNull { it.piece.id == mediaItem?.mediaId }
                if (span?.missing == true) {
                    still = null
                    stillId = null
                    player.volume = 0f
                    player.setPlaybackRate(1.0)
                    return
                }
                val photo = span?.piece?.takeIf { it.photo }
                if (photo != null) {
                    stillId = photo.id
                    val recent = delivered?.takeIf { System.nanoTime() - it.second < DELIVERED_FRESH_NANOS }?.first
                    still = Still(stills[photo.uri] ?: recent, player.currentPosition, System.nanoTime())
                }
                // ponytail: the volume switches on the app thread, a muted piece may let the first ~0.1 s through
                // in the preview; the export (#90) mutes exactly. Per-piece audio processing if it bothers.
                player.volume = if (mediaItem?.mediaId in currentMuted) 0f else 1f
                player.setPlaybackRate(currentRates[mediaItem?.mediaId] ?: 1.0)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) timeMs = currentCommitted.totalMs
            }

            override fun onPlayerError(error: PlaybackException) {
                // A clip vanished or lost its grant while the editor was open: it becomes "Clip fehlt".
                val span = currentCommitted.timed.getOrNull(player.currentMediaItemIndex)
                val copy = player.currentMediaItem?.localConfiguration?.uri?.takeIf { it.scheme == "file" }?.path
                if (copy != null) {
                    stabilized.lost(File(copy)) // the clip itself is there, the playlist takes it again
                    return
                }
                if (span != null && !span.missing && span.piece.uri !in failed) failed += span.piece.uri
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val nowRead = context.canReadAllMedia()
        if (nowRead && !canReadMedia) onMediaAccessGranted()
        canReadMedia = nowRead
        // Re-probe missing clips after returning from Google Photos or settings (skipped while our own restore dialog runs).
        if (!restoring && missing.isNotEmpty()) scope.launch { reprobe(missing) }
    }

    fun seekPlayer(t: Long) {
        val (span, offset) = committed.timedAt(t) ?: return
        val index = committed.timed.indexOf(span)
        // Right after an edit the playlist may not be set yet; it starts at the time then anyway.
        if (index < player.mediaItemCount) player.seekTo(index, (offset * span.playbackRate).roundToLong())
    }
    /** The copy the player itself plays; while levels are compared it stays on the one it had. */
    fun playerCopy(p: FilmchenClip) = stabilized.of(compare?.takeIf { it.pieceId == p.id && it.leftAt == null }?.let { p.withStabilize(it.level) } ?: p)
    val photoMimes = committed.timed.filter { !it.missing && it.piece.photo }.map { it.piece.uri to infos[it.piece.uri]?.mimeType }
    val photosProbed = committed.timed.none { !it.missing && it.piece.photo && it.piece.uri !in infos }
    val playlist = committed.timed.map { PlaylistEntry(it.piece.id, it.piece.uri, it.piece.startMs, it.piece.endMs, it.missing, it.piece.filmMs, playerCopy(it.piece)) }
    LaunchedEffect(playlist, photoMimes, photosProbed) {
        // Wait for photo MIME probes before feeding content:// images to ExoPlayer, else mimeType=null fails playback.
        if (!photosProbed) return@LaunchedEffect
        // ponytail: the whole playlist is set again after every edit (a short re-buffer); diff by id if it flickers.
        // A short wait first, so holding ‹ › at a photo sets it once at the end instead of 20 times a second.
        delay(PLAYLIST_SETTLE_MS)
        val items = committed.timed.map { span ->
            val p = span.piece
            if (span.missing) {
                MediaItem.Builder()
                    .setUri(missingPlaceholderUri)
                    .setMediaId(p.id)
                    .setImageDurationMs(p.filmMs)
                    .setMimeType("image/png")
                    .build()
            } else {
                if (p.photo) {
                    MediaItem.Builder().setUri(p.uri).setMediaId(p.id).setImageDurationMs(p.lengthMs).setMimeType(infos[p.uri]?.mimeType).build()
                } else {
                    videoItem(p, playerCopy(p))
                }
            }
        }
        if (items.isEmpty()) still = null // no video frame will come to clear the last photo
        val at = committed.timedAt(timeMs)
        player.setMediaItems(items, at?.let { committed.timed.indexOf(it.first) } ?: 0, at?.let { (it.second * it.first.playbackRate).roundToLong() } ?: 0)
        player.prepare()
        playlistNo++
    }
    LaunchedEffect(mutedIds, currentId, missing) {
        val isMissing = committed.timed.firstOrNull { it.piece.id == currentId }?.missing == true
        player.volume = if (isMissing || currentId in mutedIds) 0f else 1f
    }
    LaunchedEffect(rates, currentId) { player.setPlaybackRate(rates[currentId] ?: 1.0) }
    // ExoPlayer's audio sink caps the speed at 8x (DefaultAudioSink.MAX_PLAYBACK_SPEED). Faster pieces tenfold and
    // more (10x/20x are muted anyway) run video-only in the preview, else the audio clock held picture and line at 8x.
    var audioDisabled by remember { mutableStateOf(false) }
    LaunchedEffect(rates, currentId) {
        val off = (rates[currentId] ?: 1.0) > MAX_PLAYBACK_WITH_AUDIO
        if (off != audioDisabled) {
            audioDisabled = off
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, off)
                .build()
        }
    }
    LaunchedEffect(playing) {
        while (playing) {
            withFrameNanos { frameNanos = it }
            val span = currentCommitted.timed.getOrNull(player.currentMediaItemIndex) ?: continue
            timeMs = span.startMs + (player.currentPosition / span.playbackRate).roundToLong().coerceIn(0, span.piece.filmMs)
        }
    }
    val comparing = compare
    val compared = f.clips.firstOrNull { it.id == comparing?.pieceId && !it.photo }
    // The level in sight: the original while the chosen one is still being made.
    val comparedLevel = compared?.let { p -> p.stabilizeLevel.takeIf { stabilized.of(p) != null } }
    val brokenLayers = remember(compare?.pieceId, stabilizeOpen) { mutableStateListOf<StabilizeLevel?>() }
    val layers = comparing?.let { c ->
        // Open: all that are ready. Closed: only the one that covers the player until it shows that level itself.
        (if (stabilizeOpen) listOf(null) + StabilizeLevel.entries else listOf(comparedLevel)).mapNotNull { level ->
            val copy = level?.let { stabilized.of((compared ?: return@let null).withStabilize(it)) }
            if (compared == null || compared.uri in missing || level in brokenLayers || (level != null && copy == null)) return@mapNotNull null
            if (level == c.level && c.leftAt == null) return@mapNotNull null
            LevelLayer(level, videoItem(compared, copy), visible = level == comparedLevel) {
                brokenLayers += level
                if (copy != null) scope.launch(Dispatchers.IO) { if (!copy.file.exists()) withContext(Dispatchers.Main) { stabilized.lost(copy.file) } }
            }
        }
    }.orEmpty()
    LaunchedEffect(stabilizeOpen, editor.selectedId) {
        val p = editor.selected
        // Opened again while it still plays: the player has not moved to the chosen level yet, go on comparing.
        if (compare?.pieceId == p?.id && compare?.leftAt == null && compare != null) return@LaunchedEffect
        if (stabilizeOpen && p != null && !p.photo) compare = Compare(p.id, p.stabilizeLevel.takeIf { stabilized.of(p) != null })
    }
    LaunchedEffect(comparing, compared == null, comparedLevel, stabilizeOpen, playing, brokenLayers.size) {
        // The one [compared] belongs to, not the state: opening sets a new one in the same frame.
        val c = comparing ?: return@LaunchedEffect
        when {
            compared == null -> compare = null
            c.leftAt != null -> {}
            // No decoder left for the layer: the player loads the level itself, as before.
            comparedLevel != c.level && comparedLevel in brokenLayers -> compare = c.copy(level = comparedLevel)
            stabilizeOpen -> {}
            comparedLevel == c.level -> compare = null
            // Loading would interrupt the sound, so it waits for the next pause.
            !playing -> compare = c.copy(leftAt = playlistNo)
        }
    }

    fun setTime(t: Long) {
        timeMs = t.coerceIn(0, committed.totalMs)
        seekPlayer(timeMs)
    }

    // The exact frame under a moving trim handle.
    val peek by produceState<Bitmap?>(null, trim?.peekUri, trim?.peekMs?.div(PEEK_STEP_MS)) {
        val t = trim
        value = if (t == null) null else media.exact(t.peekUri, t.peekMs, with(density) { 360.dp.roundToPx() })
    }

    val importFailed = stringResource(R.string.filmchen_editor_import_failed)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked ->
        if (picked.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val clips = picked.mapNotNull { media.import(it, System.currentTimeMillis()) }
            if (clips.size < picked.size) message(importFailed)
            if (clips.isNotEmpty()) {
                val before = committed.totalMs
                editor.apply { FilmchenEdit.add(it, clips) }
                setTime(before)
            }
        }
    }

    val gestures = object : TimelineGestures {
        override fun tap(contentX: Float) {
            val span = shown.spanAt(contentX)?.takeIf { contentX >= 0 && contentX <= shown.widthPx }
            editor.selectedId = span?.piece?.id?.takeIf { it != editor.selectedId }
        }

        override fun panStart() {
            player.pause()
            player.setScrubbingModeEnabled(true)
            dragX = shown.xOf(timeMs)
            panRaw = dragX
        }

        override fun pan(dx: Float) {
            val raw = ((panRaw ?: dragX ?: shown.xOf(timeMs)) - dx).coerceIn(0f, shown.widthPx)
            panRaw = raw
            var x = raw
            val snapPx = with(density) { 8.dp.toPx() }
            val edge = shown.edges.firstOrNull { abs(it - x) < snapPx }
            if (edge != null) {
                if (snapEdge != edge) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                x = edge
            }
            snapEdge = edge
            dragX = x
            timeMs = shown.timeAt(x)
            seekPlayer(timeMs)
        }

        override fun zoom(factor: Float) {
            val next = (pxPerMs * factor).coerceIn(minScale, maxScale)
            // Keep panning from the same time: the drag position in the new scale.
            dragX = dragX?.let { TimelineLayout(shown.spans.map { s -> s.piece }, missing, next, missingWidth).xOf(timeMs) }
            panRaw = dragX
            pxPerMs = next
        }

        override fun panEnd() {
            dragX = null
            panRaw = null
            snapEdge = null
            player.setScrubbingModeEnabled(false)
        }

        override fun longPress(contentX: Float, screenX: Float) {
            if (readOnly) return
            val span = shown.spanAt(contentX) ?: return
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            player.pause()
            editor.selectedId = null
            reorder = Reorder(span.piece.id, shown.spans.indexOf(span), screenX)
        }

        override fun longMove(screenX: Float) {
            reorder?.fingerX = screenX
        }

        override fun longEnd() {
            val r = reorder ?: return
            val target = r.target(f.clips.size, with(density) { TILE_STEP.toPx() })
            reorder = null
            editor.apply { FilmchenEdit.move(it, r.id, target) }
            setTime(0)
        }

        override fun handleStart(left: Boolean) {
            if (readOnly) return
            val p = editor.selected ?: return
            if (p.uri in missing) return
            player.pause()
            trim = TrimDrag(p.id, left, p.startMs, p.outMs, viewX, p.uri, if (left) p.startMs else p.outMs)
        }

        override fun handleDrag(dx: Float) {
            val t = trim ?: return
            val accumPx = t.accumPx + dx
            // The way on screen is film time; the piece's range is clip time.
            val deltaMs = (accumPx / pxPerMs * (f.clips.firstOrNull { it.id == t.id }?.playbackRate ?: 1.0)).toLong()
            // Each handle moves only its own end; the other stays put.
            val next = if (t.left) {
                FilmchenEdit.trim(f, t.id, minOf(t.start0 + deltaMs, t.end0 - FilmchenEdit.MIN_PIECE_MS), t.end0)
            } else {
                FilmchenEdit.trim(f, t.id, t.start0, maxOf(t.end0 + deltaMs, t.start0 + FilmchenEdit.MIN_PIECE_MS))
            }
            val p = next.clips.first { it.id == t.id }
            // The left handle moves the piece's start (a photo's: shortens its hold): keep its right end where it is on screen.
            val leftShiftMs = if (p.photo) t.end0 - p.outMs else p.startMs - t.start0
            dragX = if (t.left) t.viewX0 - (leftShiftMs / p.playbackRate * pxPerMs).toFloat() else t.viewX0
            draft = next
            trim = t.copy(accumPx = accumPx, peekMs = if (t.left) p.startMs else (p.outMs - FRAME_MS).coerceAtLeast(p.startMs))
        }

        override fun handleEnd() {
            val t = trim ?: return
            val d = draft
            val x = dragX
            trim = null
            draft = null
            dragX = null
            if (d == null) return
            val p = d.clips.first { it.id == t.id }
            editor.apply { FilmchenEdit.trim(it, t.id, p.startMs, p.outMs) }
            if (x != null) pendingTime = TimelineLayout(d.clips, missing, pxPerMs, missingWidth).timeAt(x)
        }
    }

    // Sorting: the tile row scrolls when the finger nears an edge.
    val screenWidth = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    LaunchedEffect(reorder) {
        val r = reorder ?: return@LaunchedEffect
        val edge = with(density) { 48.dp.toPx() }
        val speed = with(density) { 6.dp.toPx() }
        while (true) {
            withFrameMillis { }
            if (r.fingerX < edge) r.shift += speed else if (r.fingerX > screenWidth - edge) r.shift -= speed
        }
    }

    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var tempoOpen by remember { mutableStateOf(false) }
    val selectFirst = stringResource(R.string.filmchen_editor_select_first)
    val tooClose = stringResource(R.string.filmchen_editor_split_too_close)
    val outside = stringResource(R.string.filmchen_editor_split_outside)
    val photoNoSplit = stringResource(R.string.filmchen_editor_photo_no_split)
    val photoNoSound = stringResource(R.string.filmchen_editor_photo_no_sound)
    val photoNoTempo = stringResource(R.string.filmchen_editor_photo_no_tempo)
    val photoNoStabilize = stringResource(R.string.filmchen_editor_photo_no_stabilize)
    val noteCrop = stringResource(R.string.filmchen_editor_stabilize_note)
    val noteCropStrong = stringResource(R.string.filmchen_editor_stabilize_note_strong)
    val noteSize = stringResource(R.string.filmchen_editor_stabilize_note_1080)
    // A sign on the picture for a few seconds, not a snackbar: that would cover the tool with its ring.
    var stabilizeNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(stabilizeNote) {
        if (stabilizeNote != null) delay(STABILIZE_NOTE_MS)
        stabilizeNote = null
    }
    val alreadyInGallery = stringResource(R.string.filmchen_editor_to_gallery_already)
    val saving = stringResource(R.string.filmchen_saving_to_gallery)
    val savedText = rememberSavedText()
    val missingNoEdit = stringResource(R.string.filmchen_editor_missing_no_edit)
    val missingNoSave = stringResource(R.string.filmchen_editor_missing_no_save)
    val restoredOne = stringResource(R.string.filmchen_editor_missing_restored_one)
    val restoreCancelled = stringResource(R.string.filmchen_editor_missing_cancelled)
    val missingGoneText = stringResource(R.string.filmchen_editor_missing_gone)
    val clipsRestoreFailed = stringResource(R.string.filmchen_clips_restore_failed)
    val resources = context.resources
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    // "Leichter Zoom" of the photo on screen, as far as its time has run (the export zooms the same way). While playing
    // it counts from when the photo appeared, not from the player position: that one lags at a change of piece (the
    // next picture got the old zoom for a frame) and steps back a little now and then (the zoom jittered).
    val shownSpan = committed.timedAt(timeMs)
    val stillPx = with(density) { 480.dp.roundToPx() }
    val nearPhotos = committed.timed.drop(shownSpan?.let { committed.timed.indexOf(it.first) } ?: 0)
        .take(PRELOAD_PIECES).filter { !it.missing && it.piece.photo }.map { it.piece.uri }
    LaunchedEffect(nearPhotos) {
        stills.keys.retainAll(nearPhotos.toSet())
        for (uri in nearPhotos) if (uri !in stills) media.still(uri, stillPx)?.let { stills[uri] = it }
    }
    val stillSpan = committed.timed.firstOrNull { !it.missing && it.piece.id == stillId }
    val stillScale = still?.let { s ->
        val span = stillSpan ?: return@let 1f
        val offset = when {
            playing -> s.offsetMs + ((frameNanos - s.shownAtNanos) / 1_000_000).coerceAtLeast(0)
            shownSpan != null && shownSpan.first == span -> shownSpan.second
            // The line already in the next or previous piece, its first frame not yet drawn.
            timeMs >= span.startMs -> span.piece.lengthMs
            else -> 0L
        }
        if (span.piece.zoom && span.piece.lengthMs > 0) FilmchenEdit.zoomAt(offset.toFloat() / span.piece.lengthMs) else 1f
    } ?: 1f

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClickLabel = stringResource(R.string.filmchen_rename)) { renaming = true },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.filmchen_back))
                    }
                },
                actions = {
                    OutlinedButton(
                        onClick = { sheet = Sheet.FORMAT },
                        enabled = !readOnly,
                        contentPadding = PaddingValues(start = 12.dp, end = 6.dp),
                    ) {
                        // "Automatisch" shows in the sheet; the bar needs the room for "Exportieren".
                        Text(format.key)
                        Icon(painterResource(R.drawable.ic_drop_down), contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Button(
                        onClick = {
                            player.pause()
                            onExport()
                        },
                        enabled = !readOnly,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                    ) { Text(stringResource(R.string.filmchen_export)) }
                    if (!readOnly) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.filmchen_editor_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                val piece = editor.selected
                                val pieceMissing = piece != null && piece.uri in missing
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.filmchen_editor_save_piece)) },
                                    // Dimmed but tappable like the tools: the tap says why.
                                    modifier = Modifier.alpha(if (piece != null && !piece.imported && !pieceMissing) 1f else 0.38f),
                                    onClick = {
                                        menuOpen = false
                                        when {
                                            piece == null -> message(selectFirst)
                                            pieceMissing -> message(missingNoSave)
                                            piece.imported -> message(alreadyInGallery)
                                            else -> {
                                                message(saving, SnackbarDuration.Indefinite) // until the result replaces it, else a second tap copies twice
                                                onSaveToGallery(piece.uri) { saved, of -> message(savedText(saved, of)) }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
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
                        key(layer.level, layer.item) {
                            LevelLayerView(
                                layer, player, active = span != null && currentId == span.piece.id, playing = playing,
                                rate = span?.playbackRate ?: 1.0, timeMs = { timeMs }, fit = compared?.fit == true,
                            )
                        }
                    }
                },
                stillOutput = stillOutput,
                format = format,
                fit = shownSpan?.first?.piece?.fit == true,
                stillFit = stillSpan?.piece?.fit == true,
                still = still?.bitmap,
                stillScale = stillScale,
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
                    EditorTimeline(shown, viewX, editor.selectedId, reorder, media, gestures, onAdd = { sheet = Sheet.ADD }, readOnly = readOnly)
                }
                if (reorder == null) {
                    TimeRow(
                        timeMs = timeMs,
                        totalMs = committed.totalMs,
                        playing = playing,
                        canPlay = committed.totalMs > 0L,
                        canUndo = !readOnly && editor.canUndo,
                        canRedo = !readOnly && editor.canRedo,
                        onPlay = {
                            if (playing) {
                                player.pause()
                            } else {
                                if (timeMs >= committed.totalMs - 50) setTime(0)
                                player.play()
                            }
                        },
                        onUndo = {
                            tempoOpen = false
                            editor.undo()
                        },
                        onRedo = {
                            tempoOpen = false
                            editor.redo()
                        },
                        onFrame = { step ->
                            player.pause()
                            // One frame of the clip at the line, at its own rate (30 or 60 fps); missing placeholders step by FRAME_MS.
                            val at = committed.timedAt(timeMs)
                            if (at == null || at.first.missing) {
                                setTime(timeMs + step * FRAME_MS)
                            } else {
                                val (span, offset) = at
                                setTime(
                                    stepFilmTime(
                                        spanStartMs = span.startMs,
                                        pieceStartMs = span.piece.startMs,
                                        pieceFilmMs = span.piece.filmMs,
                                        rate = span.piece.playbackRate,
                                        offsetMs = offset,
                                        frameMs = infos[span.piece.uri]?.frameMs ?: DEFAULT_FRAME_MS,
                                        step = step,
                                    ),
                                )
                            }
                        },
                    )
                }
            }
            val selected = editor.selected
            val selectedMissing = selected != null && selected.uri in missing
            val stabilizing: (() -> Float)? =
                selected?.takeIf { p -> wanted.any { it.id == p.id } && stabilized.pending(p) }?.let { p -> { stabilized.progressOf(p) } }
            LaunchedEffect(selected?.id, selectedMissing, readOnly) {
                if (readOnly || selected == null || selected.photo || selectedMissing) {
                    tempoOpen = false
                    stabilizeOpen = false
                }
            }
            if (!readOnly && selected?.photo == true && !selectedMissing) {
                PhotoRow(
                    holdMs = selected.lengthMs,
                    zoom = selected.zoom,
                    onHold = { ms -> editor.apply { FilmchenEdit.setHold(it, selected.id, ms) } },
                    onZoom = { on -> editor.apply { FilmchenEdit.setZoom(it, selected.id, on) } },
                )
            }
            when {
                readOnly -> {
                    val daysLeft = FilmchenLabels.daysLeft(f.clipsTrashedAt ?: 0L, now())
                    TrashedClipsBar(
                        canRestore = daysLeft > 0,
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
                }
                selectedMissing -> {
                    val piece = selected!!
                    val cause = missingCauses[piece.uri] ?: MissingClipCause.IN_TRASH
                    val restorableUris = f.clips.map { it.uri }.distinct().filter {
                        it in missing && (missingCauses[it] ?: MissingClipCause.IN_TRASH) == MissingClipCause.IN_TRASH
                    }
                    MissingClipBar(
                        cause = cause,
                        restorableCount = restorableUris.size,
                        restoring = restoring,
                        onRestore = { restoreUris(listOf(piece.uri)) },
                        onRestoreAll = { restoreUris(restorableUris) },
                        onGrantPermission = {
                            if (askedPermissionOnce) {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                                )
                            } else {
                                forReading.launch(mediaReadPermissions())
                            }
                        },
                        onRemove = { editor.apply { FilmchenEdit.remove(it, piece.id) } },
                    )
                }
                else -> if (tempoOpen && selected != null && !selected.photo) {
                    key(selected.id) {
                        TempoScale(
                            rate = selected.playbackRate,
                            onRate = { next -> editor.apply { FilmchenEdit.setRate(it, selected.id, next) } },
                            onBack = { tempoOpen = false },
                        )
                    }
                } else if (stabilizeOpen && selected != null && !selected.photo) {
                    StabilizeBar(
                        level = selected.stabilizeLevel,
                        progress = stabilizing,
                        onLevel = { level ->
                            editor.apply { FilmchenEdit.setStabilize(it, selected.id, level) }
                            val waits = level != null && editor.selected?.let(stabilized::pending) == true
                            val smaller = f.clips.any { !it.photo && (infos[it.uri]?.shortSide ?: 0) > ExportPlan.SHORT_SIDE }
                            stabilizeNote = if (!waits) null else
                                (if (level == StabilizeLevel.STRONG) noteCropStrong else noteCrop) + (if (smaller) noteSize else "")
                        },
                        onBack = { stabilizeOpen = false },
                    )
                } else Toolbar(
                    selected = selected != null,
                    photo = selected?.photo == true,
                    muted = selected?.muted == true,
                    rate = selected?.playbackRate ?: 1.0,
                    fit = selected?.fit == true,
                    stabilize = selected?.stabilizeLevel,
                    stabilizing = stabilizing,
                    removedCount = f.removed.size,
                    onSplit = {
                        player.pause()
                        val at = committed.timedAt(timeMs)
                        val span = at?.first
                        if (selected != null && span?.piece?.id != selected.id) {
                            message(outside)
                        } else if (span?.missing == true) {
                            message(missingNoEdit)
                        } else if (span?.piece?.photo == true) {
                            message(photoNoSplit)
                        } else if (span == null) {
                            message(tooClose)
                        } else {
                            val atMs = span.piece.startMs + (at.second * span.piece.playbackRate).roundToLong()
                            val ok = editor.apply { FilmchenEdit.split(it, span.piece.id, atMs) }
                            if (ok) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                editor.selectedId = null
                            } else {
                                message(tooClose)
                            }
                        }
                    },
                    onTempo = {
                        when {
                            selected == null -> message(selectFirst)
                            selected.photo -> message(photoNoTempo)
                            else -> tempoOpen = true
                        }
                    },
                    onRemove = { selected?.let { p -> editor.apply { FilmchenEdit.remove(it, p.id) } } ?: message(selectFirst) },
                    onFit = { selected?.let { p -> editor.apply { FilmchenEdit.setFit(it, p.id, !p.fit) } } ?: message(selectFirst) },
                    onMute = {
                        when {
                            selected == null -> message(selectFirst)
                            selected.photo -> message(photoNoSound)
                            else -> editor.apply { FilmchenEdit.setMuted(it, selected.id, !selected.muted) }
                        }
                    },
                    onStabilize = {
                        when {
                            selected == null -> message(selectFirst)
                            selected.photo -> message(photoNoStabilize)
                            else -> stabilizeOpen = true
                        }
                    },
                    onRemoved = { sheet = Sheet.REMOVED },
                )
            }
        }
    }

    // The latest state, not the editor's: the dialog shows the name the controller has.
    if (renaming) RenameFilmchenDialog(filmchen, rememberDateText(), onRename, onDismiss = { renaming = false })
    when (sheet) {
        Sheet.FORMAT -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            FormatSheet(
                current = FilmFormat.of(f.format),
                auto = FilmFormat.auto(f.clips.firstOrNull { it.uri !in missing }?.let { infos[it.uri]?.portrait }),
                onPick = {
                    editor.apply { g -> FilmchenEdit.setFormat(g, it) }
                    sheet = null
                },
            )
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

/**
 * Tempo in the preview: the piece's playback rate, pitch kept, as the export does it, so picture and sound of an
 * unmuted piece are the same in both.
 * ponytail: the rate switches when the player reaches the next piece, the first frames of a piece may still run at the
 * old rate; per-piece speed in the player (or a preview built by the Transformer) if that is visible.
 */
private fun ExoPlayer.setPlaybackRate(rate: Double) {
    playbackParameters = PlaybackParameters(rate.toFloat())
}

private enum class Sheet { FORMAT, ADD, REMOVED }

/** The range of [p], from its stabilized [copy] or the original (null). */
@androidx.annotation.OptIn(UnstableApi::class)
private fun videoItem(p: FilmchenClip, copy: StabilizedPreviews.Copy?): MediaItem =
    MediaItem.Builder().setUri(copy?.file?.toUri() ?: p.uri.toUri()).setMediaId(p.id)
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(p.startMs - (copy?.startMs ?: 0L))
                .setEndPositionMs(
                    when {
                        copy == null -> p.endMs ?: C.TIME_END_OF_SOURCE
                        copy.endMs > p.outMs -> p.outMs - copy.startMs
                        else -> C.TIME_END_OF_SOURCE
                    },
                )
                .build(),
        )
        .build()

/** Key for rebuilding the preview playlist whenever a piece, its range, missing state, film length or stabilized copy changes. */
private data class PlaylistEntry(
    val id: String,
    val uri: String,
    val startMs: Long,
    val endMs: Long?,
    val missing: Boolean,
    val filmMs: Long,
    val copy: StabilizedPreviews.Copy?,
)

/** A photo the player put on screen: [offsetMs] into its piece at [shownAtNanos] (System.nanoTime). */
private data class Still(val bitmap: Bitmap?, val offsetMs: Long, val shownAtNanos: Long)

/** A trim handle on the move: the piece's range when it started, the view then, the way so far, the frame to show. */
private data class TrimDrag(
    val id: String,
    val left: Boolean,
    val start0: Long,
    val end0: Long,
    val viewX0: Float,
    val peekUri: String,
    val peekMs: Long,
    val accumPx: Float = 0f,
)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun Preview(
    player: ExoPlayer,
    layers: @Composable () -> Unit,
    stillOutput: ImageOutput,
    format: FilmFormat,
    fit: Boolean,
    still: Bitmap?,
    stillFit: Boolean,
    stillScale: Float,
    peek: Bitmap?,
    stabilizing: (() -> Float)?,
    note: String?,
    missing: Boolean,
    trashedDaysLeft: Int?,
    trashEndsOn: LocalDate?,
    progress: Float,
    modifier: Modifier,
) {
    Box(modifier.fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .padding(8.dp)
                .aspectRatio(format.ratio)
                .clipToBounds()
                .border(1.dp, Color.White.copy(alpha = 0.16f)),
        ) {
            Box(Modifier.fillMaxSize()) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.filmchen_player_view, null) as PlayerView).also {
                            it.player = player
                            player.setImageOutput(stillOutput) // after PlayerView took it: photos show in the Image over it
                        }
                    },
                    update = {
                        it.resizeMode = if (fit) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                layers()
            }
            still?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = null,
                    contentScale = if (stillFit) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().background(Color.Black).graphicsLayer { scaleX = stillScale; scaleY = stillScale },
                )
            }
            if (missing && peek == null) {
                Column(
                    Modifier.fillMaxSize().background(Color(0xFF141414)).padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_warning),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.filmchen_editor_missing),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            peek?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize().background(Color.Black))
            }
            if (stabilizing != null && peek == null && !missing) {
                Box(
                    Modifier.align(Alignment.Center).size(64.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { StabilizeRing(stabilizing, Modifier.size(44.dp)) }
            }
            if (note != null) {
                Text(
                    note,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            // Clips in the trash still play for the app that made them: dim them, so they never look editable.
            if (trashedDaysLeft != null && trashEndsOn != null) TrashedVeil(trashedDaysLeft, trashEndsOn)
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress.coerceIn(0f, 1f)).height(3.dp).background(Color.White))
    }
}

/**
 * The row over the timeline (#128, like Snapchat): time / length left, ‹ play › in the middle, undo / redo right.
 * Zoom is two fingers on the timeline.
 */
@Composable
private fun TimeRow(
    timeMs: Long,
    totalMs: Long,
    playing: Boolean,
    canPlay: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    onPlay: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onFrame: (Int) -> Unit,
) {
    // Equal sides keep ‹ play › in the middle; a long time or a big font shortens the time instead of overlapping it.
    Row(Modifier.fillMaxWidth().height(CONTROLS_HEIGHT).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            // Exact to the hundredth, so a frame step shows; the length small below.
            Column(Modifier.padding(horizontal = 8.dp)) {
                Text(
                    FilmchenLabels.precise(timeMs),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "/ " + FilmchenLabels.duration(totalMs),
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onFrame(-1) }) {
                Icon(painterResource(R.drawable.ic_frame_back), contentDescription = stringResource(R.string.filmchen_editor_frame_back))
            }
            IconButton(
                onClick = onPlay,
                enabled = canPlay,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color(0xFF1B1B1B)),
            ) {
                Icon(
                    painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = stringResource(if (playing) R.string.filmchen_editor_pause else R.string.filmchen_editor_play),
                )
            }
            IconButton(onClick = { onFrame(1) }) {
                Icon(painterResource(R.drawable.ic_frame_next), contentDescription = stringResource(R.string.filmchen_editor_frame_next))
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onUndo, enabled = canUndo) {
                    Icon(painterResource(R.drawable.ic_undo), contentDescription = stringResource(R.string.filmchen_editor_undo))
                }
                IconButton(onClick = onRedo, enabled = canRedo) {
                    Icon(painterResource(R.drawable.ic_redo), contentDescription = stringResource(R.string.filmchen_editor_redo))
                }
            }
        }
    }
}

/**
 * The selected photo's hold time with ‹ › in [FilmchenEdit.HOLD_STEP_MS] steps (holding a button repeats, faster
 * the longer it is held) and its "Leichter Zoom".
 */
@Composable
private fun PhotoRow(holdMs: Long, zoom: Boolean, onHold: (Long) -> Unit, onZoom: (Boolean) -> Unit) {
    val hold by rememberUpdatedState(holdMs)
    val step by rememberUpdatedState(onHold)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.filmchen_editor_hold), style = MaterialTheme.typography.bodyMedium)
        RepeatButton(R.drawable.ic_frame_back, stringResource(R.string.filmchen_editor_hold_less), enabled = holdMs > FilmchenEdit.MIN_HOLD_MS) {
            step(hold - FilmchenEdit.HOLD_STEP_MS)
        }
        Text(
            FilmchenLabels.seconds(holdMs),
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.Center,
            modifier = Modifier.width(52.dp),
        )
        RepeatButton(R.drawable.ic_frame_next, stringResource(R.string.filmchen_editor_hold_more), enabled = holdMs < FilmchenEdit.MAX_HOLD_MS) {
            step(hold + FilmchenEdit.HOLD_STEP_MS)
        }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.toggleable(value = zoom, role = Role.Switch, onValueChange = onZoom),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.filmchen_editor_zoom), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
            Switch(checked = zoom, onCheckedChange = null)
        }
    }
}

/** A button that fires on press and then repeats while held, from [REPEAT_START_MS] down to [REPEAT_FAST_MS]. */
@Composable
private fun RepeatButton(icon: Int, description: String, enabled: Boolean, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    val live by rememberUpdatedState(enabled)
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .alpha(if (enabled) 1f else 0.38f)
            .semantics {
                contentDescription = description
                role = Role.Button
                if (enabled) onClick { step(); true }
            }
            .pointerInput(Unit) {
                // ponytail: every step is its own undo step and save; one step per press if undoing a long hold annoys.
                coroutineScope {
                    awaitEachGesture {
                        awaitFirstDown()
                        if (!live) return@awaitEachGesture
                        val repeat = launch {
                            step()
                            var wait = REPEAT_START_MS
                            while (live) {
                                delay(wait)
                                step()
                                wait = (wait * 3 / 4).coerceAtLeast(REPEAT_FAST_MS)
                            }
                        }
                        waitForUpOrCancellation()
                        repeat.cancel()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = null)
    }
}

/** Up to seven tools: they wrap into a second row on a narrow screen or a big font instead of cutting their labels. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Toolbar(
    selected: Boolean,
    photo: Boolean,
    muted: Boolean,
    rate: Double,
    fit: Boolean,
    stabilize: StabilizeLevel?,
    stabilizing: (() -> Float)?,
    removedCount: Int,
    onSplit: () -> Unit,
    onTempo: () -> Unit,
    onRemove: () -> Unit,
    onFit: () -> Unit,
    onMute: () -> Unit,
    onStabilize: () -> Unit,
    onRemoved: () -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceAround) {
        Tool(R.drawable.ic_cut, stringResource(R.string.filmchen_editor_split), enabled = !photo, on = false, onSplit)
        Tool(R.drawable.ic_speed, stringResource(R.string.filmchen_editor_tempo, FilmchenLabels.tempo(rate)), selected && !photo, on = abs(rate - 1.0) > FilmchenEdit.RATE_TOLERANCE, onTempo)
        Tool(R.drawable.ic_delete, stringResource(R.string.filmchen_editor_remove), selected, on = false, onRemove)
        Tool(R.drawable.ic_fit, stringResource(R.string.filmchen_editor_fit), selected, on = fit, onFit)
        Tool(
            if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up,
            stringResource(if (muted) R.string.filmchen_editor_sound_off else R.string.filmchen_editor_sound_on),
            selected && !photo,
            on = muted,
            onMute,
        )
        val stabilizeText = when (stabilize) {
            null -> R.string.filmchen_editor_stabilize
            StabilizeLevel.NORMAL -> R.string.filmchen_editor_stabilize_normal
            StabilizeLevel.STRONG -> R.string.filmchen_editor_stabilize_strong
        }
        Tool(R.drawable.ic_stabilize, stringResource(stabilizeText), selected && !photo, on = stabilize != null, onStabilize, ring = stabilizing)
        if (removedCount > 0) {
            Tool(R.drawable.ic_restore, stringResource(R.string.filmchen_editor_removed, removedCount), enabled = true, on = false, onRemoved)
        }
    }
}

/** How far the stabilized picture is; turns while it waits for its turn (0). */
@Composable
internal fun StabilizeRing(progress: () -> Float, modifier: Modifier, stroke: Dp = 3.dp) {
    if (progress() > 0f) {
        CircularProgressIndicator(progress = progress, modifier = modifier, color = Color.White, strokeWidth = stroke, trackColor = Color.White.copy(alpha = 0.25f))
    } else {
        CircularProgressIndicator(modifier = modifier, color = Color.White, strokeWidth = stroke)
    }
}

/** A disabled tool still answers a tap (with "tap a piece first"), so it is only dimmed. */
@Composable
private fun Tool(icon: Int, label: String, enabled: Boolean, on: Boolean, onClick: () -> Unit, ring: (() -> Float)? = null) {
    Column(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .semantics { if (on) this.selected = true }
            .alpha(if (enabled) 1f else 0.38f)
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier
                    .then(if (on) Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(8.dp)) else Modifier)
                    .padding(2.dp),
            )
            // Around the icon, over its padding: the row keeps its height.
            if (ring != null) StabilizeRing(ring, Modifier.matchParentSize().requiredSize(38.dp))
        }
        Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false)
    }
}

/**
 * Bottom bar for a #118 "Clips gelöscht" Filmchen opened read-only (#113): only the atomic "Clips wiederherstellen"
 * action (or the 30-day expired notice), keeping the #118 invariant intact.
 */
/** Over the preview of a Filmchen whose clips are in the trash: what it is and when the trash empties. */
@Composable
private fun TrashedVeil(days: Int, endsOn: LocalDate) {
    Column(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.filmchen_editor_clips_in_trash), style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.Center)
        Text(
            pluralStringResource(R.plurals.filmchen_editor_clips_trash_ends, days, days, rememberDateText()(endsOn)),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TrashedClipsBar(canRestore: Boolean, restoring: Boolean, onRestoreAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canRestore) {
            Button(onClick = onRestoreAll, enabled = !restoring) {
                Icon(painterResource(R.drawable.ic_restore), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.filmchen_clips_restore))
            }
        } else {
            Text(
                stringResource(R.string.filmchen_editor_clips_trashed_expired),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Bottom bar when a missing clip is selected (#113): all editing tools are locked.
 * - [MissingClipCause.IN_TRASH]: only "Wiederherstellen" (plus "Alle wiederherstellen (N)" when multiple clips are in trash).
 * - [MissingClipCause.NEEDS_PERMISSION]: "Zugriff erlauben" (never offers removal while clips might still exist).
 * - [MissingClipCause.PERMANENTLY_GONE] / [MissingClipCause.UNREADABLE] / [MissingClipCause.PICKER_IMPORT]:
 *   clear reason + non-destructive "Entfernen" so the Filmchen is never trapped permanently.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MissingClipBar(
    cause: MissingClipCause,
    restorableCount: Int,
    restoring: Boolean,
    onRestore: () -> Unit,
    onRestoreAll: () -> Unit,
    onGrantPermission: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (cause) {
            MissingClipCause.IN_TRASH -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(onClick = onRestore, enabled = !restoring) {
                        Icon(painterResource(R.drawable.ic_restore), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.filmchen_editor_missing_restore))
                    }
                    if (restorableCount > 1) {
                        FilledTonalButton(onClick = onRestoreAll, enabled = !restoring) {
                            Text(stringResource(R.string.filmchen_editor_missing_restore_all, restorableCount))
                        }
                    }
                }
            }
            MissingClipCause.NEEDS_PERMISSION -> {
                Text(
                    stringResource(R.string.filmchen_editor_missing_needs_permission),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                Button(onClick = onGrantPermission) {
                    Text(stringResource(R.string.filmchen_backup_access_allow))
                }
            }
            MissingClipCause.PERMANENTLY_GONE,
            MissingClipCause.UNREADABLE,
            MissingClipCause.PICKER_IMPORT,
            -> {
                val hint = when (cause) {
                    MissingClipCause.PERMANENTLY_GONE -> R.string.filmchen_editor_missing_gone
                    MissingClipCause.UNREADABLE -> R.string.filmchen_editor_missing_unreadable
                    MissingClipCause.PICKER_IMPORT -> R.string.filmchen_editor_missing_picker
                    else -> R.string.filmchen_editor_missing_gone
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = onRemove) {
                        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.filmchen_editor_remove))
                    }
                }
            }
        }
    }
}

/** "Hinzufügen": clips from the gallery, or filming into this Filmchen right away. */
@Composable
private fun AddSheet(onGallery: () -> Unit, onCamera: () -> Unit) {
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(R.string.filmchen_editor_add), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        ListItem(
            headlineContent = { Text(stringResource(R.string.filmchen_editor_add_gallery)) },
            supportingContent = { Text(stringResource(R.string.filmchen_editor_add_gallery_text)) },
            leadingContent = { Icon(painterResource(R.drawable.ic_to_gallery), contentDescription = null) },
            modifier = Modifier.clickable(onClick = onGallery),
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.filmchen_editor_add_camera)) },
            supportingContent = { Text(stringResource(R.string.filmchen_editor_add_camera_text)) },
            leadingContent = { Icon(painterResource(R.drawable.ic_videocam), contentDescription = null) },
            modifier = Modifier.clickable(onClick = onCamera),
        )
    }
}

@Composable
private fun FormatSheet(current: FilmFormat?, auto: FilmFormat, onPick: (FilmFormat?) -> Unit) {
    val names = mapOf(
        FilmFormat.PORTRAIT to stringResource(R.string.filmchen_format_portrait),
        FilmFormat.LANDSCAPE to stringResource(R.string.filmchen_format_landscape),
        FilmFormat.SQUARE to stringResource(R.string.filmchen_format_square),
    )
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(R.string.filmchen_editor_format_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            stringResource(R.string.filmchen_editor_format_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        Option(stringResource(R.string.filmchen_editor_format_auto_option), stringResource(R.string.filmchen_editor_format_auto_supporting, names.getValue(auto)), current == null) { onPick(null) }
        FilmFormat.entries.forEach { Option(names.getValue(it), null, current == it) { onPick(it) } }
    }
}

@Composable
private fun RemovedSheet(f: Filmchen, missing: Set<String>, media: EditorMedia, onBringBack: (String) -> Unit) {
    val density = LocalDensity.current
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(R.string.filmchen_editor_removed, f.removed.size), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            stringResource(R.string.filmchen_editor_removed_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        LazyColumn {
            items(f.removed, key = { it.piece.id }) { r ->
                val p = r.piece
                val gone = p.uri in missing
                val thumb by produceState<Bitmap?>(null, p.uri, p.startMs) {
                    value = if (gone) null else media.thumb(p.uri, p.startMs, with(density) { 48.dp.roundToPx() })
                }
                ListItem(
                    headlineContent = {
                        Text(if (gone) stringResource(R.string.filmchen_editor_missing) else FilmchenLabels.duration(p.filmMs))
                    },
                    supportingContent = {
                        if (!gone) {
                            Text(
                                if (p.photo) {
                                    stringResource(R.string.filmchen_editor_photo_piece, FilmchenLabels.seconds(p.lengthMs))
                                } else {
                                    stringResource(R.string.filmchen_editor_piece_range, FilmchenLabels.precise(p.startMs), FilmchenLabels.precise(p.outMs))
                                },
                            )
                        }
                    },
                    leadingContent = {
                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            thumb?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                ?: Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingContent = {
                        FilledTonalButton(onClick = { onBringBack(p.id) }) { Text(stringResource(R.string.filmchen_editor_bring_back)) }
                    },
                )
            }
        }
    }
}

private const val FRAME_MS = 33L // about one frame, for the trim peek and a missing clip; ‹ › use the clip's rate
private const val PEEK_STEP_MS = 40L
private const val PLAYLIST_SETTLE_MS = 250L

private const val STABILIZE_NOTE_MS = 5_000L
private const val PRELOAD_PIECES = 4 // the piece at the line and the next three
private const val DELIVERED_FRESH_NANOS = 200_000_000L
private const val REPEAT_START_MS = 400L
private const val REPEAT_FAST_MS = 50L
private const val MAX_PLAYBACK_WITH_AUDIO = 8.0
