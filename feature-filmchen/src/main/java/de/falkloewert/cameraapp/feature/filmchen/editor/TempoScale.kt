package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.components.RangeRow
import de.falkloewert.cameraapp.core.ui.components.StepWheelPill
import de.falkloewert.cameraapp.core.ui.components.WheelCell
import de.falkloewert.cameraapp.core.ui.components.pillSurface
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlin.math.abs
import kotlin.math.ln

/**
 * What there is to choose for one piece, by the rate its file runs in real time at ([FilmchenEdit.tempos]). All tempos are
 * those the viewer sees. [recorded] is the one the file has by itself: 1x, for a slow motion slower.
 */
internal class Tempos(val realTimeRate: Double) {
    val recorded = FilmchenEdit.recordedTempo(realTimeRate)

    /** All of the wheel. */
    val steps = FilmchenEdit.tempos(realTimeRate)

    /** Those in the pill, and those with a big stroke on the wheel. */
    val stops = pick(0.125, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0).take(MAX_STOPS)
    val marks = pick(if (same(recorded, 1.0)) 0.2 else recorded, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0)

    private fun pick(vararg some: Double) = steps.filter { step -> same(step, recorded) || some.any { same(it, step) } }

    /** The wheel's step for [tempo]; one that is not on it (old 1/3x) has the nearest by ratio. */
    fun step(tempo: Double): Int = nearest(steps, tempo)

    /**
     * The pill's place for [tempo], the nearest by ratio. Those of 1x and [recorded] are their own only: they are the ways
     * back. So a tempo between them stays between them.
     */
    fun stop(tempo: Double): Int {
        val own = stops.indexOfFirst { same(it, tempo) }
        if (own >= 0) return own
        val near = stops.filter { !same(it, 1.0) && !same(it, recorded) && (it < 1.0) == (tempo < 1.0) && (it < recorded) == (tempo < recorded) }
        return if (near.isEmpty()) nearest(stops, tempo) else stops.indexOf(near[nearest(near, tempo)])
    }

    private fun nearest(tempos: List<Double>, tempo: Double): Int = tempos.indices.minBy { abs(ln(tempos[it] / tempo)) }

    companion object {
        /** As wide as the wheel. */
        private const val MAX_STOPS = 6

        fun same(a: Double, b: Double) = abs(a - b) < FilmchenEdit.RATE_TOLERANCE
    }
}

/**
 * The handles of [piece]'s speed range after the finger moved them from [now] to [startMs] and [endMs]: within the piece,
 * a frame apart, only the one it has.
 */
internal fun movedRange(piece: FilmchenClip, now: LongRange, startMs: Long, endMs: Long): LongRange =
    if (startMs != now.first) {
        startMs.coerceIn(piece.startMs, maxOf(piece.startMs, now.last - FilmchenEdit.MIN_RANGE_MS))..now.last
    } else {
        now.first..endMs.coerceIn(minOf(piece.outMs, now.first + FilmchenEdit.MIN_RANGE_MS), piece.outMs)
    }

/** Where the handles stand: at the piece's ends without a range, or where one is out of sight. */
internal val FilmchenClip.handles: LongRange
    get() = speedRange?.let { it.startMs.coerceIn(startMs, outMs)..it.endMs.coerceIn(startMs, outMs) } ?: startMs..outMs

internal val BAR_HEIGHT = 84.dp
private val HANDLES_HEIGHT = 48.dp
private val BUTTON_ROOM = 55.dp // a 411 dp wide phone still has it in the middle

/**
 * The tempo of a piece, like the speed of a time lapse: the common ones in a pill, dragged sideways it is a wheel with
 * all of them, the badge above says how long the piece gets. The grey ring is the tempo it was recorded at. The two
 * handles above say where in the piece the tempo holds (#222), as in the gallery; outside it runs in real time.
 * [onTempo] and [onRange] come with a tap or when the finger lets go, so a drag is one undo step and the timeline does
 * not jump along; [onPeek] gets the clip time under a handle meanwhile, null after. Left the way back, right the one to
 * the recorded tempo.
 */
@Composable
internal fun TempoScale(
    piece: FilmchenClip,
    realTimeRate: Double,
    onTempo: (Double) -> Unit,
    onRange: (LongRange) -> Unit,
    onPeek: (Long?) -> Unit,
    onBack: () -> Unit,
) {
    val tempos = remember(realTimeRate) { Tempos(realTimeRate) }
    var turned by remember(tempos) { mutableStateOf<Int?>(null) }
    var dragged by remember(piece) { mutableStateOf<LongRange?>(null) }
    val peek by rememberUpdatedState(onPeek)
    DisposableEffect(Unit) { onDispose { peek(null) } }
    val tempo = piece.playbackRate / realTimeRate
    val shown = turned?.let(tempos.steps::get) ?: tempo
    val stop = tempos.stop(shown)
    val stops = tempos.stops.mapIndexed { index, value -> if (index == stop) shown else value }
    val description = stringResource(R.string.filmchen_editor_tempo_wheel)
    val recordedWord = stringResource(R.string.filmchen_editor_tempo_recorded)
    BoxWithConstraints(Modifier.fillMaxWidth().height(BAR_HEIGHT + HANDLES_HEIGHT - BADGE_ROOM).padding(bottom = 4.dp), contentAlignment = Alignment.BottomStart) {
        // The badge needs the room above the pill while the wheel turns.
        Presence(if (turned == null) Presence.SHOWN else Presence.GONE, Modifier.align(Alignment.TopCenter)) {
            val handles = dragged ?: piece.handles
            RangeRow(
                label = stringResource(R.string.filmchen_editor_tempo_range),
                tempo = FilmchenLabels.tempo(shown),
                description = stringResource(R.string.filmchen_editor_tempo_range_ends),
                tag = VideoTool.EDITOR_SPEED_RANGE.name,
                startMs = handles.first,
                endMs = handles.last,
                fromMs = piece.startMs,
                toMs = piece.outMs,
                slowInside = shown < 1.0,
                onChange = { start, end ->
                    val next = movedRange(piece, handles, start, end)
                    if (next != handles) {
                        dragged = next
                        // The end itself no longer belongs to it.
                        onPeek(if (next.first != handles.first) next.first else next.last - FRAME_MS)
                    }
                },
                onFinish = {
                    onPeek(null)
                    dragged?.let(onRange)
                    dragged = null
                },
            )
        }
        // In the middle, right under the timeline's line; only a narrow screen makes it give way to the back button.
        val start = maxOf((maxWidth - CameraUiMetrics.WheelWidth) / 2, BUTTON_ROOM)
        RoundButton(R.drawable.ic_chevron_left, stringResource(R.string.filmchen_editor_tempo_back), Modifier.padding(start = 6.dp), onClick = onBack)
        // On a narrow screen there is no room for it, the pill has that tempo too.
        if (maxWidth >= start + CameraUiMetrics.WheelWidth + BUTTON_ROOM) {
            Presence(
                if (Tempos.same(shown, tempos.recorded)) Presence.DIMMED else Presence.SHOWN,
                Modifier.align(Alignment.BottomEnd).padding(end = 6.dp),
            ) {
                RoundButton(
                    R.drawable.ic_replay,
                    stringResource(R.string.filmchen_editor_tempo_reset, FilmchenLabels.tempo(tempos.recorded)),
                    onClick = { onTempo(tempos.recorded) },
                )
            }
        }
        Box(Modifier.padding(start = start).width(CameraUiMetrics.WheelWidth), contentAlignment = Alignment.Center) {
            Box(Modifier.pillSurface(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                StepWheelPill(
                    description = description,
                    state = FilmchenLabels.tempo(shown),
                    count = tempos.steps.size,
                    marks = remember(tempos) { tempos.marks.associate { tempos.steps.indexOf(it) to FilmchenLabels.tempo(it) } },
                    badge = { step ->
                        val next = tempos.steps[step]
                        "${FilmchenLabels.tempo(next)} = ${FilmchenLabels.length(piece.copy(rate = next * realTimeRate, speed = 1).filmMs)}"
                    },
                    step = tempos.step(shown),
                    allowed = tempos.steps.indices,
                    onStep = { turned = it },
                    cells = stops.mapIndexed { index, value ->
                        val text = FilmchenLabels.tempo(value)
                        val recorded = Tempos.same(tempos.stops[index], tempos.recorded)
                        WheelCell(label = text, description = if (recorded) "$text, $recordedWord" else text, ringed = recorded)
                    },
                    selected = stop,
                    onCell = { onTempo(tempos.stops[it]) },
                    wayOut = false,
                    onRelease = {
                        turned?.let { onTempo(tempos.steps[it]) }
                        turned = null
                    },
                )
            }
        }
    }
}

/** What the handles may take of the badge's room above the pill, it is only there while they are not. */
private val BADGE_ROOM = 28.dp

@Composable
private fun RoundButton(icon: Int, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Icon(painterResource(icon), contentDescription = description)
    }
}
