package de.falkloewert.cameraapp.v2

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.Orientation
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.PillSelectionSpring
import de.falkloewert.cameraapp.core.ui.components.pillSelectionCircle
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

/** Cell under [x] in a pill of [count] cells, clamped to its cells (0 when empty or unmeasured). */
internal fun choiceCellIndex(x: Float, cellWidth: Float, count: Int): Int =
    if (cellWidth <= 0f || count <= 0) 0 else (x / cellWidth).toInt().coerceIn(0, count - 1)

/** Cell under [x] in the night choice pill, clamped to its cells. */
internal fun nightCellIndex(x: Float, cellWidth: Float): Int =
    choiceCellIndex(x, cellWidth, NIGHT_CHOICES.size)

/**
 * Shared selection pill above the shutter in the zoom pill's look (#288, #265): the active circle glides with
 * [PillSelectionSpring], tapping or dragging across cells switches the active option with a haptic tick while the
 * pill itself stays still.
 */
@Composable
internal fun <T> ChoicePill(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    description: @Composable (T) -> String,
    tag: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val colors = CameraChromeColors
    val currentOptions by rememberUpdatedState(options)
    val current by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val view = LocalView.current
    fun pick(choice: T, tick: Boolean) {
        if (choice == current) return
        if (tick) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        select(choice)
    }
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val position = animateFloatAsState(
        selectedIndex.toFloat(),
        PillSelectionSpring,
        label = "choiceSelection",
    )
    Row(
        modifier = modifier
            .width(CameraUiMetrics.zoomPillWidth(options.size))
            .height(CameraUiMetrics.ZoomPillHeight)
            .clip(CircleShape)
            .background(colors.overlayContainer)
            .selectableGroup()
            .pointerInput(options) {
                val cell = CameraUiMetrics.ZoomCellSize.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var dragged = false
                    var lastIndex = choiceCellIndex(down.position.x, cell, currentOptions.size)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val pos = change.position
                        val list = currentOptions
                        if (list.isEmpty()) break
                        if (!change.pressed) {
                            change.consume()
                            if (!dragged) {
                                pick(list[choiceCellIndex(pos.x, cell, list.size)], tick = true)
                            }
                            break
                        }
                        if (!dragged && (pos - down.position).getDistance() >= viewConfiguration.touchSlop) {
                            dragged = true
                        }
                        if (dragged) {
                            val index = choiceCellIndex(pos.x, cell, list.size)
                            if (index != lastIndex) {
                                lastIndex = index
                                pick(list[index], tick = true)
                            }
                            change.consume()
                        }
                    }
                }
            }
            .pillSelectionCircle(
                position = { position.value },
                count = options.size,
                radius = CameraUiMetrics.ZoomActiveCircleDiameter / 2,
                color = colors.cameraAccent,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { choice ->
            val active = choice == selected
            val cellLabel = label(choice)
            val cellDescription = description(choice)
            Box(
                modifier = Modifier
                    .size(CameraUiMetrics.ZoomCellSize)
                    .testTag(tag(choice))
                    // Like the zoom stops; not selectable(), the pill's own gesture takes the taps.
                    .semantics(mergeDescendants = true) {
                        role = Role.RadioButton
                        this.selected = active
                        contentDescription = cellDescription
                        onClick {
                            pick(choice, tick = true)
                            true
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = cellLabel,
                    style = CameraTextStyles.zoomStop,
                    color = colors.primaryGlyph,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Night choice of the night tile (#218): the small limit pill above and the pill Aus/Auto/Max/Astro in the zoom
 * pill's look (#288). The active circle glides like the zoom selection with the shared spring; dragging across the
 * pill switches cells like a tap, the pill itself stays still (Falk 2026-12-19). The limit pill shows the reference
 * for Auto and Max, fades in and away, and is gone while Off. Astro is the long-exposure astro mode of #224.
 */
@Composable
internal fun NightSettingPill(
    setting: NightSetting,
    onSelect: (NightSetting) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CameraChromeColors
    val limitSeconds = setting.takeIf { it == NightSetting.AUTO || it == NightSetting.MAX }?.let(::nightLimitSeconds)
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        FadeAway(limitSeconds, slide = Orientation.Vertical) { seconds ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.night_limit, seconds),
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
        }
        ChoicePill(
            options = NIGHT_CHOICES,
            selected = setting,
            label = { stringResource(it.labelRes()) },
            description = { stringResource(it.labelRes()) },
            tag = { "${Control.NIGHT_SETTING.name}_${it.name}" },
            onSelect = onSelect,
        )
    }
}

private fun NightSetting.labelRes(): Int = when (this) {
    NightSetting.OFF -> R.string.night_setting_off
    NightSetting.AUTO -> R.string.night_setting_auto
    NightSetting.MAX -> R.string.night_setting_max
    NightSetting.ASTRO -> R.string.night_setting_astro
}
