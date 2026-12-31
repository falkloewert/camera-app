package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.RepeatButton
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R

/**
 * The row over the timeline (#128, like Snapchat): time / length left, ‹ play › in the middle, undo / redo right.
 * Zoom is two fingers on the timeline. [looping]: a piece is selected, play repeats it; a small sign on play says so.
 */
@Composable
internal fun TimeRow(
    timeMs: Long,
    totalMs: Long,
    playing: Boolean,
    looping: Boolean,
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
            Box {
                IconButton(
                    onClick = onPlay,
                    enabled = canPlay,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                ) {
                    Icon(
                        painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = stringResource(
                            when {
                                playing -> R.string.filmchen_editor_pause
                                looping -> R.string.filmchen_editor_play_loop
                                else -> R.string.filmchen_editor_play
                            },
                        ),
                    )
                }
                FadeAway(looping.takeIf { it }, Modifier.align(Alignment.BottomEnd)) {
                    Icon(
                        painterResource(R.drawable.ic_loop),
                        contentDescription = null, // the button says it
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp).size(14.dp),
                    )
                }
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
internal fun PhotoRow(holdMs: Long, zoom: Boolean, onHold: (Long) -> Unit, onZoom: (Boolean) -> Unit) {
    val hold by rememberUpdatedState(holdMs)
    val step by rememberUpdatedState(onHold)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.filmchen_editor_hold), style = MaterialTheme.typography.bodyMedium)
        RepeatButton(
            R.drawable.ic_frame_back,
            stringResource(R.string.filmchen_editor_hold_less),
            enabled = holdMs > FilmchenEdit.MIN_HOLD_MS,
            startDelayMs = REPEAT_START_MS,
            initialRepeatMs = REPEAT_START_MS * 3 / 4,
            minRepeatMs = REPEAT_FAST_MS,
        ) {
            step(hold - FilmchenEdit.HOLD_STEP_MS)
        }
        Text(
            FilmchenLabels.seconds(holdMs),
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.Center,
            modifier = Modifier.width(52.dp),
        )
        RepeatButton(
            R.drawable.ic_frame_next,
            stringResource(R.string.filmchen_editor_hold_more),
            enabled = holdMs < FilmchenEdit.MAX_HOLD_MS,
            startDelayMs = REPEAT_START_MS,
            initialRepeatMs = REPEAT_START_MS * 3 / 4,
            minRepeatMs = REPEAT_FAST_MS,
        ) {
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

private const val REPEAT_START_MS = 400L
private const val REPEAT_FAST_MS = 50L
