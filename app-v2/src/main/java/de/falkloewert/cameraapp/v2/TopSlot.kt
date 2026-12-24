package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.filmchen.FilmchenRecordingMark
import kotlinx.coroutines.delay

private const val TIMER_TICK_MS = 250L

@Composable
internal fun SpeedRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm), verticalAlignment = Alignment.CenterVertically) {
        content()
    }
}

@Composable
internal fun SpeedChip(speed: String, active: Boolean, description: String, onClick: () -> Unit) =
    HeaderChip("$speed${ZoomFormatter.MULTIPLICATION_SIGN}", active, description, onClick)

@Composable
internal fun HeaderChip(label: String, active: Boolean, description: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colors = FilterChipDefaults.filterChipColors(
        containerColor = overlayContainer(),
        labelColor = scheme.onSurface,
        selectedContainerColor = scheme.primary,
        selectedLabelColor = scheme.onPrimary,
    )
    FilterChip(
        selected = active,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
        colors = colors,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/** What the slot over the viewfinder shows; one at a time, the first that applies. */
internal enum class TopSlot { RECORDING, MIC_HINT, SLOW_MOTION, TIME_LAPSE, TRAILS, HOLD_STILL, NONE }

internal fun topSlot(state: CameraScreenState) = when {
    state.isRecording -> TopSlot.RECORDING
    state.showMicHint -> TopSlot.MIC_HINT
    state.slowMotionRates.isNotEmpty() -> TopSlot.SLOW_MOTION
    state.timeLapseFactors.isNotEmpty() -> TopSlot.TIME_LAPSE
    state.trailKinds.isNotEmpty() -> TopSlot.TRAILS
    state.holdStill -> TopSlot.HOLD_STILL
    else -> TopSlot.NONE
}

/** While a night photo is taken; a live region, so TalkBack says it too. */
@Composable
internal fun HoldStillHint() {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = scheme.primary,
        contentColor = scheme.onPrimary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_night),
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
            Text(stringResource(R.string.night_hold_still), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * Red dot and running time, ticking from the recording start the ViewModel noted and standing still from
 * [stoppedAt]; while [paused] the dot turns grey. Slow motion says so, a time lapse ([timeLapseFactor]) adds the
 * clip length so far, a clip into a Filmchen shows its [filmchenName].
 */
@Composable
internal fun RecordingTimer(
    startedAt: Long?,
    stoppedAt: Long?,
    paused: Boolean,
    mode: CaptureMode,
    timeLapseFactor: Int?,
    filmchenName: String? = null,
) {
    val elapsed by produceState(initialValue = 0L, startedAt, stoppedAt) {
        if (startedAt != null && stoppedAt != null) value = stoppedAt - startedAt
        while (startedAt != null && stoppedAt == null) {
            value = monotonicMillis() - startedAt
            delay(TIMER_TICK_MS)
        }
    }
    Surface(shape = CircleShape, color = overlayContainer()) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val dot = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else CameraChromeColors.videoAccent
            Box(Modifier.size(10.dp).background(dot, CircleShape))
            Text(
                text = timeLapseFactor?.let { formatTimeLapse(elapsed, it) } ?: formatElapsed(elapsed),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
            filmchenName?.let { FilmchenRecordingMark(it) }
            if (mode == CaptureMode.SLOW_MOTION) {
                Text(
                    text = stringResource(R.string.mode_slow_motion),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** Video without microphone permission records silent clips; the chip says so and asks again on tap. */
@Composable
internal fun MicHint(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val description = stringResource(R.string.mic_hint_description)
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(R.string.mic_hint), style = MaterialTheme.typography.labelLarge) },
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_mic_off),
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = overlayContainer(),
            labelColor = scheme.onSurface,
            leadingIconContentColor = scheme.onSurface,
        ),
        modifier = Modifier.semantics { contentDescription = description },
    )
}
