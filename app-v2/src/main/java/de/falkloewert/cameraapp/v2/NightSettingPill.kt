package de.falkloewert.cameraapp.v2

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

internal val NIGHT_CHOICES = listOf(NightSetting.OFF, NightSetting.AUTO, NightSetting.MAX, NightSetting.ASTRO)

/** Reference limit the info pill names for Auto and Max (#218); the extension has no exact limit yet (#135). */
internal const val NIGHT_LIMIT_AUTO_SECONDS = 3
internal const val NIGHT_LIMIT_MAX_SECONDS = 6

internal fun nightLimitSeconds(setting: NightSetting): Int =
    if (setting == NightSetting.MAX) NIGHT_LIMIT_MAX_SECONDS else NIGHT_LIMIT_AUTO_SECONDS

/** Cell under [x] in the night choice pill, clamped to its cells. */
internal fun nightCellIndex(x: Float, cellWidth: Float): Int =
    if (cellWidth <= 0f) 0 else (x / cellWidth).toInt().coerceIn(0, NIGHT_CHOICES.lastIndex)

/**
 * Night choice of the night tile (#218): the small limit pill above and the pill Aus/Auto/Max/Astro in the zoom
 * pill's look. Dragging across the pill switches cells like a tap; the pill itself stays still (Falk 2026-12-19).
 * The limit pill shows the reference for Auto and Max and leaves while Off. Astro is a greyed placeholder
 * ("Kommt bald"), a drag skips it.
 */
@Composable
internal fun NightSettingPill(
    setting: NightSetting,
    onSelect: (NightSetting) -> Unit,
    onHint: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CameraChromeColors
    val soon = stringResource(R.string.pro_soon)
    val current by rememberUpdatedState(setting)
    val select by rememberUpdatedState(onSelect)
    val hint by rememberUpdatedState(onHint)
    val view = LocalView.current
    fun pick(choice: NightSetting, tick: Boolean) {
        if (choice == current) return
        if (tick) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        select(choice)
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (setting == NightSetting.AUTO || setting == NightSetting.MAX) {
            Text(
                text = stringResource(R.string.night_limit, nightLimitSeconds(setting)),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.overlayContainer)
                    .padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs)
                    .testTag("NIGHT_SETTING_INFO"),
                style = CameraTextStyles.zoomStop,
                color = colors.primaryGlyph,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.height(CameraSpacing.Sm))
        }
        Row(
            modifier = Modifier
                .width(CameraUiMetrics.zoomPillWidth(NIGHT_CHOICES.size))
                .height(CameraUiMetrics.ZoomPillHeight)
                .clip(CircleShape)
                .background(colors.overlayContainer)
                .selectableGroup()
                .pointerInput(Unit) {
                    val cell = CameraUiMetrics.ZoomCellSize.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var dragged = false
                        var lastIndex = nightCellIndex(down.position.x, cell)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val position = change.position
                            if (!change.pressed) {
                                change.consume()
                                if (!dragged) {
                                    val choice = NIGHT_CHOICES[nightCellIndex(position.x, cell)]
                                    if (choice == NightSetting.ASTRO) hint(soon) else pick(choice, tick = true)
                                }
                                break
                            }
                            if (!dragged && (position - down.position).getDistance() >= viewConfiguration.touchSlop) {
                                dragged = true
                            }
                            if (dragged) {
                                val index = nightCellIndex(position.x, cell)
                                if (index != lastIndex) {
                                    lastIndex = index
                                    val choice = NIGHT_CHOICES[index]
                                    if (choice != NightSetting.ASTRO) pick(choice, tick = true)
                                }
                                change.consume()
                            }
                        }
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NIGHT_CHOICES.forEach { choice ->
                val active = choice == setting
                val enabled = choice != NightSetting.ASTRO
                val label = stringResource(choice.labelRes())
                Box(
                    modifier = Modifier
                        .size(CameraUiMetrics.ZoomCellSize)
                        .testTag("${Control.NIGHT_SETTING.name}_${choice.name}")
                        .semantics {
                            selected = active
                            contentDescription = label
                            if (!enabled) stateDescription = soon
                            onClick {
                                if (enabled) pick(choice, tick = true) else hint(soon)
                                true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (active) {
                        Box(Modifier.size(CameraUiMetrics.ZoomActiveCircleDiameter).background(colors.cameraAccent, CircleShape))
                    }
                    Text(
                        text = label,
                        style = CameraTextStyles.zoomStop,
                        color = when {
                            active -> colors.cameraOnAccent
                            enabled -> colors.primaryGlyph
                            else -> colors.primaryGlyph.copy(alpha = LOCKED_ALPHA)
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun NightSetting.labelRes(): Int = when (this) {
    NightSetting.OFF -> R.string.night_setting_off
    NightSetting.AUTO -> R.string.night_setting_auto
    NightSetting.MAX -> R.string.night_setting_max
    NightSetting.ASTRO -> R.string.night_setting_astro
}
