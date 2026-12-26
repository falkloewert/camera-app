package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.MorphPill
import de.falkloewert.cameraapp.core.ui.components.PillPlace
import de.falkloewert.cameraapp.core.ui.components.ZoomChip
import de.falkloewert.cameraapp.core.ui.components.ZoomControl
import de.falkloewert.cameraapp.core.ui.components.zoomStopsKey
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing

/**
 * What the one pill above the shutter is right now (#374). There is only one: opening the sheet or picking another tile
 * turns it into the next, nothing is swapped. A new control there is a new case here.
 */
@Immutable
internal sealed interface ShutterPill {
    /** The same key stays the same content and updates in place. */
    val key: Any

    data class Zoom(val chips: List<ZoomChip>) : ShutterPill {
        override val key get() = zoomStopsKey(chips)
    }

    /** Brightness and warmth are one ruler that slides to the other value. */
    data class Ruler(val value: RulerValue, val text: String) : ShutterPill {
        override val key get() = "ruler"
    }

    data class Night(val setting: NightSetting) : ShutterPill {
        override val key get() = "night"
    }

    data class Speed(val options: SpeedSettingOptions) : ShutterPill {
        override val key get() = "speed"
    }

    /** One tile of the time-lapse sheet. */
    data class Lapse(val dial: LapseDial, val setting: LapseSetting) : ShutterPill {
        override val key get() = dial
    }
}

/** Null: nothing to show, or a rebind has left the sliders without values for a moment. */
internal fun shutterPill(state: CameraScreenState, panelOpen: Boolean, tile: Control?): ShutterPill? = when {
    !panelOpen -> state.zoomChips.takeIf { it.isNotEmpty() }?.let(ShutterPill::Zoom)
    tile == Control.PRO_NIGHT && ControlMap.allows(state.screenMode, Control.NIGHT_SETTING) ->
        ShutterPill.Night(state.nightChoice ?: NightSetting.OFF)
    lapseDial(state, tile) != null -> state.lapse?.let { ShutterPill.Lapse(checkNotNull(lapseDial(state, tile)), it) }
    tile == Control.PRO_SPEED && ControlMap.allows(state.screenMode, Control.SPEED_SETTING) ->
        state.speedSettingOptions()?.let(ShutterPill::Speed)
    else -> tile?.takeIf { it in proTiles }?.let(state::ruler)?.let { ShutterPill.Ruler(it, rulerText(it, state.adjustmentBadge)) }
}

private fun lapseDial(state: CameraScreenState, tile: Control?): LapseDial? =
    LapseDial.of(tile)?.takeIf { state.screenMode == ScreenMode.TIME_LAPSE && ControlMap.allows(state.screenMode, it.setting) }

/** What stands in the small pill above the big one. */
@Immutable
private sealed interface PillInfo {
    data class Value(val ruler: ShutterPill.Ruler) : PillInfo
    data class NightLimit(val seconds: Int) : PillInfo
    data class Lapse(val setting: LapseSetting) : PillInfo
}

private fun ShutterPill.info(): PillInfo? = when (this) {
    is ShutterPill.Ruler -> PillInfo.Value(this)
    is ShutterPill.Night -> nightLimit(setting)?.let(PillInfo::NightLimit)
    is ShutterPill.Lapse -> PillInfo.Lapse(setting)
    is ShutterPill.Zoom, is ShutterPill.Speed -> null
}

/** The pill above the shutter with its small one on top. During a rebind the last one stays, locked, instead of blinking. */
@Composable
internal fun ShutterPillSlot(
    state: CameraScreenState,
    panelOpen: Boolean,
    tile: Control?,
    pinching: Boolean,
    glyphAngle: State<Float>,
    viewModel: CameraViewModel,
    onHint: (String) -> Unit,
) {
    val pill = shutterPill(state, panelOpen, tile)
    var last by remember { mutableStateOf(pill) }
    if (pill != null || !state.isBinding) last = pill
    fun set(control: Control, step: Int) {
        if (control == Control.PRO_BRIGHTNESS) viewModel.setExposure(step)
        else viewModel.setWarmth(step.toFloat() / WARMTH_STEPS)
    }
    // The wheel's badge takes the small pill's place.
    var turning by remember { mutableStateOf<LapseDial?>(null) }
    FadeAway(last) { shown ->
        Locked(pill == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                FadeAway(shown.info().takeUnless { turning != null }) { info ->
                    Box(Modifier.padding(bottom = CameraSpacing.Sm)) {
                        MorphPill(info, overlayContainer(), keyOf = { it::class }) {
                            when (it) {
                                is PillInfo.Value -> ProRulerValue(it.ruler) { set(it.ruler.value.control, 0) }
                                is PillInfo.NightLimit -> NightLimit(it.seconds)
                                is PillInfo.Lapse -> LapseSummary(it.setting)
                            }
                        }
                    }
                }
                MorphPill(shown, overlayContainer(), keyOf = ShutterPill::key, place = PillPlace.ABOVE_SHUTTER) {
                    when (it) {
                        is ShutterPill.Zoom -> Tagged(Control.ZOOM) {
                            ZoomControl(
                                chips = it.chips,
                                range = state.zoomRange.min..state.zoomRange.max,
                                onZoom = viewModel::setZoom,
                                pinching = pinching && !panelOpen,
                                // The microphone would pick up the ticks.
                                haptics = !state.isRecording,
                                glyphAngle = glyphAngle,
                            )
                        }
                        is ShutterPill.Ruler -> ProRuler(it) { step -> set(it.value.control, step) }
                        is ShutterPill.Night -> Tagged(Control.NIGHT_SETTING) {
                            NightSettingPill(it.setting, viewModel::selectNightSetting)
                        }
                        is ShutterPill.Speed -> Tagged(Control.SPEED_SETTING) {
                            SpeedSettingPill(it.options) { picked -> viewModel.setSlowMotionRate(picked.fps) }
                        }
                        is ShutterPill.Lapse -> Tagged(it.dial.setting) {
                            LapsePill(
                                it.dial, it.setting, glyphAngle,
                                onSet = { value ->
                                    when (it.dial) {
                                        LapseDial.SPEED -> value?.let { factor -> viewModel.setTimeLapseFactor(factor.toInt()) }
                                        LapseDial.RECORDING -> viewModel.setTimeLapseLimit(value?.let(TimeLapseLimit::Recording))
                                        LapseDial.CLIP -> viewModel.setTimeLapseLimit(value?.let(TimeLapseLimit::Clip))
                                    }
                                },
                                // A pill on its way out must not speak for the next one.
                                onTurning = { open -> if (open) turning = it.dial else if (turning == it.dial) turning = null },
                                onHint = onHint,
                            )
                        }
                    }
                }
            }
        }
    }
}
