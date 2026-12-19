package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Pure UI descriptor for one selectable entry in [ModeBar].
 */
@Immutable
data class CameraModeItem(
    val id: String,
    val label: String,
)

/**
 * Constants and canonical mode presets for [ModeBar] (`docs/DESIGN-SYSTEM.md` §6.5).
 */
object ModeBarDefaults {
    /** The 32 dp label sits inside a full 48 dp touch target. */
    val Height = CameraUiMetrics.ModeBarHeight

    const val MODE_PHOTO = "photo"
    const val MODE_NIGHT = "night"
    const val MODE_VIDEO = "video"
    const val MODE_SLOW_MOTION = "slow_motion"
    const val MODE_TIME_LAPSE = "time_lapse"

    val DefaultPhotoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_PHOTO, label = "Foto"),
        CameraModeItem(id = MODE_NIGHT, label = "Nacht"),
    )

    val DefaultVideoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_VIDEO, label = "Video"),
        CameraModeItem(id = MODE_SLOW_MOTION, label = "Zeitlupe"),
        CameraModeItem(id = MODE_TIME_LAPSE, label = "Zeitraffer"),
    )
}

private const val SNAP_MS = 300

/** A change from the camera (lens, world or dual) re-centers without selecting a mode a second time. */
@Composable
fun ModeBar(
    modes: List<CameraModeItem>,
    selectedModeId: String,
    onModeSelected: (CameraModeItem) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val active = modes.indexOfFirst { it.id == selectedModeId }
    if (active < 0) return
    val select by rememberUpdatedState(onModeSelected)
    // Size every stop for the widest localized label in its selected weight, including pill padding.
    val labelStyle = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    val widest = remember(modes, labelStyle, measurer) {
        val style = labelStyle.copy(fontWeight = FontWeight.SemiBold)
        modes.maxOf { measurer.measure(it.label, style, maxLines = 1).size.width }
    }
    key(modes, active, enabled) {
        val pager = rememberPagerState(initialPage = active) { modes.size }
        val scope = rememberCoroutineScope()
        val canScroll = enabled && modes.size > 1
        if (canScroll) {
            LaunchedEffect(pager) {
                val index = snapshotFlow { pager.settledPage }.first { it != active }
                select(modes[index])
            }
        }
        BoxWithConstraints(modifier.fillMaxWidth().height(ModeBarDefaults.Height).selectableGroup()) {
            val cell = with(LocalDensity.current) { maxOf(96.dp, widest.toDp() + 40.dp).coerceAtMost(maxWidth) }
            HorizontalPager(
                state = pager,
                pageSize = PageSize.Fixed(cell),
                contentPadding = PaddingValues(horizontal = (maxWidth - cell) / 2),
                userScrollEnabled = canScroll,
                flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = tween(SNAP_MS)),
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }.drawWithCache {
                    val edge = (40.dp.toPx() / size.width).coerceAtMost(0.5f)
                    val mask = Brush.horizontalGradient(
                        0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent,
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(mask, blendMode = BlendMode.DstIn)
                    }
                },
            ) { index ->
                val mode = modes[index]
                val selected = index == pager.currentPage
                val colors = MaterialTheme.colorScheme
                Box(
                    Modifier.fillMaxSize().testTag("mode_${mode.id}")
                        .semantics { contentDescription = mode.label }
                        .selectable(
                            selected = selected, enabled = canScroll, role = Role.RadioButton,
                            onClick = { scope.launch { pager.animateScrollToPage(index, animationSpec = tween(SNAP_MS)) } },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.heightIn(min = 32.dp)
                            .background(if (selected) colors.secondary else Color.Transparent, CircleShape)
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = labelStyle.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                shadow = if (selected) null else Shadow(Color.Black, blurRadius = 5f),
                            ),
                            color = if (selected) colors.onSecondary else colors.primary,
                        )
                    }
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
            modes = ModeBarDefaults.DefaultVideoModes,
            selectedModeId = ModeBarDefaults.MODE_VIDEO,
            onModeSelected = {},
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFFFFFFF)
@Composable
private fun ModeBarBrightViewfinderPreview() {
    CameraAppTheme {
        ModeBar(
            modes = ModeBarDefaults.DefaultPhotoModes,
            selectedModeId = ModeBarDefaults.MODE_PHOTO,
            onModeSelected = {},
        )
    }
}
