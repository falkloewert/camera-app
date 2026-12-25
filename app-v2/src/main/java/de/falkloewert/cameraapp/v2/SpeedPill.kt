package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter

/** One selectable speed option in [SpeedSettingPill], immutable so [FadeAway] can hold it during fade-out. */
@Immutable
internal data class SpeedOption(
    val mode: ScreenMode,
    val factor: Int,
    val fps: Int? = null,
)

/** Snapshot of the speed choice pill passed to [FadeAway] so its options stay non-empty while fading out. */
@Immutable
internal data class SpeedSettingOptions(
    val options: List<SpeedOption>,
    val selected: SpeedOption,
)

@DrawableRes
internal fun speedModeIcon(mode: ScreenMode): Int =
    if (mode == ScreenMode.SLOW_MOTION) CoreUiR.drawable.ic_shutter_slow_motion else CoreUiR.drawable.ic_shutter_time_lapse

internal fun speedChipLabel(mode: ScreenMode, factor: Int): String =
    if (mode == ScreenMode.SLOW_MOTION) "1/$factor${ZoomFormatter.MULTIPLICATION_SIGN}" else "$factor${ZoomFormatter.MULTIPLICATION_SIGN}"

/** Display order of slow-motion choices in the pill: stronger slow-down on the left (e.g. `1/8× · 1/4×`). */
internal fun slowMotionDisplayOrder(rates: List<SlowMotionRateChip>): List<SlowMotionRateChip> = rates.reversed()

internal fun CameraScreenState.speedSettingOptions(): SpeedSettingOptions? = when (screenMode) {
    ScreenMode.SLOW_MOTION -> {
        val ordered = slowMotionDisplayOrder(slowMotionRates)
        val active = ordered.firstOrNull { it.active } ?: return null
        SpeedSettingOptions(
            options = ordered.map { SpeedOption(ScreenMode.SLOW_MOTION, it.factor, it.fps) },
            selected = SpeedOption(ScreenMode.SLOW_MOTION, active.factor, active.fps),
        )
    }
    ScreenMode.TIME_LAPSE -> {
        val active = timeLapseFactors.firstOrNull { it.active } ?: return null
        SpeedSettingOptions(
            options = timeLapseFactors.map { SpeedOption(ScreenMode.TIME_LAPSE, it.factor) },
            selected = SpeedOption(ScreenMode.TIME_LAPSE, active.factor),
        )
    }
    else -> null
}

/**
 * Strength pill in the dock's right context slot (#265): mode symbol and active factor in the same shape as the
 * night and pano pills. A tap opens the sheet on [Control.PRO_SPEED] while [SpeedPillState.open] is true.
 */
@Composable
internal fun SpeedPill(pill: SpeedPillState, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val modeLabel = stringResource(if (pill.mode == ScreenMode.SLOW_MOTION) R.string.mode_slow_motion else R.string.mode_time_lapse)
    val valueDesc = stringResource(
        if (pill.mode == ScreenMode.SLOW_MOTION) R.string.slow_motion_rate else R.string.time_lapse_factor,
        pill.factor,
    )
    DockPill(
        icon = speedModeIcon(pill.mode),
        text = speedChipLabel(pill.mode, pill.factor),
        description = stringResource(R.string.speed_pill, modeLabel, valueDesc),
        onTap = onTap.takeIf { pill.open },
        modifier = modifier,
    )
}

/** Speed choices over the shutter while [Control.PRO_SPEED] is open (#265), sharing [ChoicePill] with the night sheet. */
@Composable
internal fun SpeedSettingPill(
    setting: SpeedSettingOptions,
    onSelect: (SpeedOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    ChoicePill(
        options = setting.options,
        selected = setting.selected,
        label = { speedChipLabel(it.mode, it.factor) },
        description = {
            stringResource(
                if (it.mode == ScreenMode.SLOW_MOTION) R.string.slow_motion_rate else R.string.time_lapse_factor,
                it.factor,
            )
        },
        tag = { "${Control.SPEED_SETTING.name}_${it.factor}" },
        onSelect = onSelect,
        modifier = modifier,
    )
}
