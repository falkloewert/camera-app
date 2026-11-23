package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

/**
 * Pure UI descriptor for one selectable entry in [ModeBar].
 */
@Immutable
data class CameraModeItem(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val contentDescription: String = label,
)

/**
 * Measured constants and canonical mode presets for [ModeBar] (`docs/DESIGN-SYSTEM.md` §6.5).
 */
object ModeBarDefaults {
    val Height = CameraUiMetrics.ModeBarHeight
    val EdgeFadeWidth = CameraUiMetrics.ModeBarEdgeFadeWidth
    val ItemSpacing = 6.dp
    val PillHorizontalPadding = 16.dp
    const val DISABLED_ITEM_ALPHA: Float = 0.5f

    const val MODE_PHOTO = "photo"
    const val MODE_PANORAMA = "panorama"
    const val MODE_PORTRAIT = "portrait"
    const val MODE_VIDEO = "video"
    const val MODE_SLOW_MOTION = "slow_motion"
    const val MODE_TIME_LAPSE = "time_lapse"

    val DefaultPhotoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_PANORAMA, label = "Panorama"),
        CameraModeItem(id = MODE_PHOTO, label = "Foto"),
        CameraModeItem(id = MODE_PORTRAIT, label = "Porträt"),
    )

    val DefaultVideoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_VIDEO, label = "Video"),
        CameraModeItem(id = MODE_SLOW_MOTION, label = "Zeitlupe"),
        CameraModeItem(id = MODE_TIME_LAPSE, label = "Zeitraffer"),
    )
}

/**
 * Horizontal camera mode carousel implementing `docs/DESIGN-SYSTEM.md` §2.1, §3 & §6.5:
 * - Active mode uses the light sage pill (`cameraAccent` `#D3E8D8`) with `#000000` SemiBold (600)
 *   text.
 * - Inactive modes render over a subtle translucent dark scrim with a soft text shadow and
 *   high-contrast Medium (500) text so labels remain readable even over bright viewfinder areas
 *   (PM-6 / bright-viewfinder contrast requirement).
 * - 40 dp edge alpha fade on both horizontal edges.
 * - Setting [visible] to `false` hides the bar while preserving its vertical space (no layout jump
 *   during active recording).
 */
@Composable
fun ModeBar(
    modes: List<CameraModeItem>,
    selectedModeId: String,
    onModeSelected: (CameraModeItem) -> Unit,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    enabled: Boolean = true,
) {
    val chrome = CameraAppTheme.chromeColors
    val textStyles = CameraAppTheme.textStyles
    val listState = rememberLazyListState()

    val selectedIndex = modes.indexOfFirst { it.id == selectedModeId }
    LaunchedEffect(selectedIndex, modes.size) {
        if (selectedIndex in modes.indices) {
            listState.animateScrollToItem(index = selectedIndex)
        }
    }

    val inactiveShadow = Shadow(
        color = Color(0xCC000000),
        offset = Offset(0f, 1f),
        blurRadius = 4f,
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ModeBarDefaults.Height)
            .graphicsLayer {
                alpha = if (visible) 1f else 0f
            },
        contentAlignment = Alignment.Center,
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(ModeBarDefaults.Height)
                .selectableGroup()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    val fadePx = ModeBarDefaults.EdgeFadeWidth.toPx()
                    if (size.width > fadePx * 2f) {
                        val fadeFraction = (fadePx / size.width).coerceIn(0f, 0.45f)
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colorStops = arrayOf(
                                    0f to Color.Transparent,
                                    fadeFraction to Color.Black,
                                    (1f - fadeFraction) to Color.Black,
                                    1f to Color.Transparent,
                                ),
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(
                space = ModeBarDefaults.ItemSpacing,
                alignment = Alignment.CenterHorizontally,
            ),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(horizontal = ModeBarDefaults.EdgeFadeWidth),
            userScrollEnabled = visible && enabled,
        ) {
            items(
                items = modes,
                key = { it.id },
            ) { mode ->
                val isSelected = mode.id == selectedModeId
                val isItemEnabled = visible && enabled && mode.enabled
                val pillBackground = when {
                    isSelected -> chrome.cameraAccent
                    else -> chrome.modeBarInactiveScrim
                }
                val labelColor = when {
                    isSelected -> chrome.cameraOnAccent
                    !mode.enabled -> chrome.modeBarInactive.copy(alpha = ModeBarDefaults.DISABLED_ITEM_ALPHA)
                    else -> chrome.modeBarInactiveOnScrim
                }
                val textStyle = if (isSelected) {
                    textStyles.modeBarActive
                } else {
                    textStyles.modeBarInactive.copy(shadow = inactiveShadow)
                }

                Box(
                    modifier = Modifier
                        .height(ModeBarDefaults.Height)
                        .clip(CircleShape)
                        .background(pillBackground)
                        .semantics { this.contentDescription = mode.contentDescription }
                        .selectable(
                            selected = isSelected,
                            enabled = isItemEnabled,
                            role = Role.Tab,
                            onClick = { onModeSelected(mode) },
                        )
                        .padding(horizontal = ModeBarDefaults.PillHorizontalPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = mode.label,
                        color = labelColor,
                        style = textStyle,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun ModeBarDarkPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultPhotoModes,
            selectedModeId = ModeBarDefaults.MODE_PHOTO,
            onModeSelected = {},
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF)
@Composable
private fun ModeBarBrightViewfinderPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultVideoModes,
            selectedModeId = ModeBarDefaults.MODE_VIDEO,
            onModeSelected = {},
        )
    }
}
