package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.export.ExportPlan
import de.falkloewert.cameraapp.feature.filmchen.message
import kotlinx.coroutines.CoroutineScope

/** How fast this piece's file has to run for real time; as chosen with its range while [infos] do not say yet. */
internal fun FilmchenClip.realTimeRate(infos: Map<String, ClipInfo?>): Double = infos[uri]?.realTimeRate ?: speedRange?.realTimeRate ?: 1.0

/** The toolbar with what each tool does to the [selected] piece. */
@Composable
internal fun PieceToolbar(
    editor: FilmchenEditorState,
    f: Filmchen,
    selected: FilmchenClip?,
    committed: TimelineLayout,
    timeline: EditorTimelineState,
    player: ExoPlayer,
    infos: Map<String, ClipInfo?>,
    stabilized: StabilizedPreviews,
    wanted: List<FilmchenClip>,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onTempoOpen: () -> Unit,
    onStabilizeNote: (String?) -> Unit,
    onRemoved: () -> Unit,
    single: Boolean = false, // one gallery video (#389), see SingleVideo
) {
    val haptic = LocalHapticFeedback.current
    fun message(text: String) = snackbar.message(scope, text)
    val selectFirst = stringResource(R.string.filmchen_editor_select_first)
    val tooClose = stringResource(R.string.filmchen_editor_split_too_close)
    val outside = stringResource(R.string.filmchen_editor_split_outside)
    val photoNoSplit = stringResource(R.string.filmchen_editor_photo_no_split)
    val photoNoSound = stringResource(R.string.filmchen_editor_photo_no_sound)
    val photoNoTempo = stringResource(R.string.filmchen_editor_photo_no_tempo)
    val photoNoStabilize = stringResource(R.string.filmchen_editor_photo_no_stabilize)
    val noteCrop = stringResource(R.string.filmchen_editor_stabilize_note)
    val noteCropSize = stringResource(R.string.filmchen_editor_stabilize_note_1080)
    val missingNoEdit = stringResource(R.string.filmchen_editor_missing_no_edit)
    val keepOne = stringResource(R.string.filmchen_video_keep_one)
    val canRemove = !single || f.clips.size > 1
    Toolbar(
        canRemove = canRemove,
        // Without another format the video fills its own frame anyway.
        showFit = !single || f.format != null,
        selected = selected != null,
        photo = selected?.photo == true,
        muted = selected?.muted == true,
        tempo = selected?.let { it.asSeen.playbackRate / it.realTimeRate(infos) } ?: 1.0,
        tempoChanged = selected?.asSeen?.let { it.speedRange != null || !Tempos.same(it.playbackRate, 1.0) } == true,
        fit = selected?.fit == true,
        stabilize = selected?.photo == false && selected.stabilize,
        stabilizing = selected?.takeIf { p -> wanted.any { it.id == p.id } && stabilized.pending(p) }?.let { p -> { stabilized.progressOf(p) } },
        removedCount = if (single) 0 else f.removed.size,
        onSplit = {
            player.pause()
            val at = committed.timedAt(timeline.timeMs)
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
                val atMs = span.piece.startMs + span.positionAt(at.second)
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
                else -> onTempoOpen()
            }
        },
        onRemove = {
            when {
                !canRemove -> message(keepOne)
                selected == null -> message(selectFirst)
                else -> editor.apply { FilmchenEdit.remove(it, selected.id) }
            }
        },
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
                else -> {
                    editor.apply { FilmchenEdit.setStabilize(it, selected.id, !selected.stabilize) }
                    onStabilizeNote(when {
                        selected.stabilize || !stabilized.pending(selected) -> null
                        f.clips.any { !it.photo && (infos[it.uri]?.shortSide ?: 0) > ExportPlan.SHORT_SIDE } -> noteCropSize
                        else -> noteCrop
                    })
                }
            }
        },
        onRemoved = onRemoved,
    )
}

/** Up to seven tools: they wrap into a second row on a narrow screen or a big font instead of cutting their labels. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Toolbar(
    canRemove: Boolean,
    showFit: Boolean,
    selected: Boolean,
    photo: Boolean,
    muted: Boolean,
    tempo: Double,
    tempoChanged: Boolean, // from what the file has by itself
    fit: Boolean,
    stabilize: Boolean,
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
    FlowRow(
        // "Entfernt (n)" may open a second row: the row glides open, the preview above with it.
        Modifier.fillMaxWidth().animateContentSize(tween(FADE_MS, easing = SLIDE_EASING)).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        Tool(R.drawable.ic_cut, stringResource(R.string.filmchen_editor_split), enabled = !photo, on = false, onSplit)
        Tool(R.drawable.ic_speed, stringResource(R.string.filmchen_editor_tempo, FilmchenLabels.tempo(tempo)), selected && !photo, on = tempoChanged, onTempo)
        Tool(R.drawable.ic_delete, stringResource(R.string.filmchen_editor_remove), selected && canRemove, on = false, onRemove)
        if (showFit) Tool(R.drawable.ic_fit, stringResource(R.string.filmchen_editor_fit), selected, on = fit, onFit)
        Tool(
            if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up,
            stringResource(if (muted) R.string.filmchen_editor_sound_off else R.string.filmchen_editor_sound_on),
            selected && !photo,
            on = muted,
            onMute,
        )
        Tool(R.drawable.ic_stabilize, stringResource(R.string.filmchen_editor_stabilize), selected && !photo, on = stabilize, onStabilize, ring = stabilizing)
        if (removedCount > 0) {
            Tool(R.drawable.ic_restore, stringResource(R.string.filmchen_editor_removed, removedCount), enabled = true, on = false, onRemoved)
        }
    }
}

/** How far the stabilized picture is; turns while it waits for its turn (0). */
@Composable
internal fun StabilizeRing(progress: () -> Float, modifier: Modifier) {
    if (progress() > 0f) {
        CircularProgressIndicator(progress = progress, modifier = modifier, color = MaterialTheme.colorScheme.primary, strokeWidth = 3.dp, trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    } else {
        CircularProgressIndicator(modifier = modifier, color = MaterialTheme.colorScheme.primary, strokeWidth = 3.dp)
    }
}

/** A disabled tool still answers a tap (with "tap a piece first"), so it is only dimmed and TalkBack reads "unavailable". */
@Composable
private fun Tool(icon: Int, label: String, enabled: Boolean, on: Boolean, onClick: () -> Unit, ring: (() -> Float)? = null) {
    val unavailable = stringResource(R.string.filmchen_unavailable)
    Column(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                if (on) this.selected = true
                if (!enabled) stateDescription = unavailable
            }
            .alpha(if (enabled) 1f else CameraUiMetrics.DisabledAlpha)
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
                    .then(if (on) Modifier.background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small) else Modifier)
                    .padding(2.dp),
            )
            // Around the icon, over its padding: the row keeps its height.
            if (ring != null) StabilizeRing(ring, Modifier.matchParentSize().requiredSize(38.dp))
        }
        Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false)
    }
}
