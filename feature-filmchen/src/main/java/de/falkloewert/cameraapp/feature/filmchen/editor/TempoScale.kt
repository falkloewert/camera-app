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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenEdit
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.components.StepWheelPill
import de.falkloewert.cameraapp.core.ui.components.WheelCell
import de.falkloewert.cameraapp.core.ui.components.pillSurface
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToLong

/** The tempos in the pill; all of [FilmchenEdit.RATES] are on its wheel, those in [TEMPO_MARKS] with a big stroke. */
internal val TEMPO_STOPS = listOf(0.25, 0.5, 1.0, 2.0, 5.0, 10.0)
internal val TEMPO_MARKS = listOf(0.2, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0)

/** The wheel's step for [rate]; one that is not on it (old 1/3x) has the nearest by ratio. */
internal fun tempoStep(rate: Double): Int = nearest(FilmchenEdit.RATES, rate)

/** The pill's place for [rate], the nearest by ratio. The one of 1x is its own only: it is the way back to normal. */
internal fun tempoStop(rate: Double): Int {
    if (abs(rate - 1.0) < FilmchenEdit.RATE_TOLERANCE) return TEMPO_STOPS.indexOf(1.0)
    return TEMPO_STOPS.indexOf(TEMPO_STOPS.filter { it != 1.0 && (it < 1.0) == (rate < 1.0) }.let { it[nearest(it, rate)] })
}

private fun nearest(rates: List<Double>, rate: Double): Int = rates.indices.minBy { abs(ln(rates[it] / rate)) }

internal val BAR_HEIGHT = 84.dp
private val BUTTON_ROOM = 55.dp // a 411 dp wide phone still has it in the middle

/**
 * The tempo of a piece, like the speed of a time lapse: the common ones in a pill, dragged sideways it is a wheel with
 * all of them, the badge above says how long the piece of [lengthMs] gets. [onRate] comes with a tap or when the finger
 * lets go, so a drag is one undo step and the timeline does not jump along. Left the way back, right the one to 1x.
 */
@Composable
internal fun TempoScale(rate: Double, lengthMs: Long, onRate: (Double) -> Unit, onBack: () -> Unit) {
    var turned by remember { mutableStateOf<Int?>(null) }
    val shown = turned?.let(FilmchenEdit.RATES::get) ?: rate
    val stop = tempoStop(shown)
    val stops = TEMPO_STOPS.mapIndexed { index, value -> if (index == stop) shown else value }
    val description = stringResource(R.string.filmchen_editor_tempo_wheel)
    // The badge needs the room above the pill.
    BoxWithConstraints(Modifier.fillMaxWidth().height(BAR_HEIGHT).padding(bottom = 4.dp), contentAlignment = Alignment.BottomStart) {
        // In the middle, right under the timeline's line; only a narrow screen makes it give way to the back button.
        val start = maxOf((maxWidth - CameraUiMetrics.WheelWidth) / 2, BUTTON_ROOM)
        RoundButton(R.drawable.ic_chevron_left, stringResource(R.string.filmchen_editor_tempo_back), Modifier.padding(start = 6.dp), onClick = onBack)
        // On a narrow screen there is no room for it, the pill has 1x too.
        if (maxWidth >= start + CameraUiMetrics.WheelWidth + BUTTON_ROOM) {
            Presence(
                if (abs(shown - 1.0) < FilmchenEdit.RATE_TOLERANCE) Presence.DIMMED else Presence.SHOWN,
                Modifier.align(Alignment.BottomEnd).padding(end = 6.dp),
            ) {
                RoundButton(R.drawable.ic_replay, stringResource(R.string.filmchen_editor_tempo_reset), onClick = { onRate(1.0) })
            }
        }
        Box(Modifier.padding(start = start).width(CameraUiMetrics.WheelWidth), contentAlignment = Alignment.Center) {
            Box(Modifier.pillSurface(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                StepWheelPill(
                    description = description,
                    state = FilmchenLabels.tempo(shown),
                    count = FilmchenEdit.RATES.size,
                    marks = remember { TEMPO_MARKS.associate { FilmchenEdit.RATES.indexOf(it) to FilmchenLabels.tempo(it) } },
                    badge = { step ->
                        val next = FilmchenEdit.RATES[step]
                        "${FilmchenLabels.tempo(next)} = ${FilmchenLabels.length((lengthMs / next).roundToLong())}"
                    },
                    step = tempoStep(shown),
                    allowed = FilmchenEdit.RATES.indices,
                    onStep = { turned = it },
                    cells = stops.map { FilmchenLabels.tempo(it).let { text -> WheelCell(label = text, description = text) } },
                    selected = stop,
                    onCell = { onRate(TEMPO_STOPS[it]) },
                    wayOut = false,
                    onRelease = {
                        turned?.let { onRate(FilmchenEdit.RATES[it]) }
                        turned = null
                    },
                )
            }
        }
    }
}

@Composable
private fun RoundButton(icon: Int, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Icon(painterResource(icon), contentDescription = description)
    }
}
