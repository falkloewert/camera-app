package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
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
    const val MODE_ASTRO = "astro"
    const val MODE_VIDEO = "video"
    const val MODE_SLOW_MOTION = "slow_motion"
    const val MODE_TIME_LAPSE = "time_lapse"

    val DefaultPhotoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_PHOTO, label = "Foto"),
        CameraModeItem(id = MODE_NIGHT, label = "Nacht"),
        CameraModeItem(id = MODE_ASTRO, label = "Astro"),
    )

    val DefaultVideoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_VIDEO, label = "Video"),
        CameraModeItem(id = MODE_SLOW_MOTION, label = "Zeitlupe"),
        CameraModeItem(id = MODE_TIME_LAPSE, label = "Zeitraffer"),
    )
}

private val ModeSnap = tween<Float>(300, easing = CubicBezierEasing(0.2f, 0f, 0.2f, 1f))

/** Pager flips the sign of the offset when the next page becomes the nearest one. */
internal fun modeLabelWidth(widths: List<Int>, page: Int, offset: Float): Float {
    val neighbour = if (offset >= 0f) page + 1 else page - 1
    val current = widths[page]
    return lerp(current.toFloat(), widths.getOrElse(neighbour) { current }.toFloat(), kotlin.math.abs(offset))
}

/**
 * Tracks user drag gestures on the mode bar pager so only user-initiated swipes trigger mode
 * selection (never external camera state syncs or taps that already selected immediately).
 */
internal class ModeBarSwipeTracker {
    var userDragPending: Boolean = false
        private set

    fun onTapOrExternalSync() {
        userDragPending = false
    }

    /**
     * Returns the page index to select if a user swipe just committed to a page other than
     * [active], or null otherwise.
     */
    fun onPagerState(
        isDragged: Boolean,
        isScrolling: Boolean,
        targetPage: Int,
        settledPage: Int,
        active: Int,
        canScroll: Boolean,
    ): Int? {
        if (isDragged) {
            if (canScroll) userDragPending = true
            return null
        }
        if (!userDragPending) return null
        val candidate = if (isScrolling) targetPage else settledPage
        if (canScroll && candidate != active) {
            userDragPending = false
            return candidate
        }
        if (!isScrolling) {
            userDragPending = false
        }
        return null
    }
}

private data class PagerSyncSnapshot(
    val isDragged: Boolean,
    val isScrolling: Boolean,
    val targetPage: Int,
    val settledPage: Int,
)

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
    // A single strip of text moves through the fixed pill. Keep glyph metrics constant during the swipe.
    val labelStyle = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val widths = remember(modes, labelStyle, measurer) {
        modes.map { measurer.measure(it.label, labelStyle, maxLines = 1).size.width }
    }
    key(modes) {
        val pager = rememberPagerState(initialPage = active) { modes.size }
        val scope = rememberCoroutineScope()
        val canScroll = enabled && modes.size > 1
        val currentActive by rememberUpdatedState(active)
        val currentCanScroll by rememberUpdatedState(canScroll)
        val isDragged = pager.interactionSource.collectIsDraggedAsState()
        val swipeTracker = remember(pager) { ModeBarSwipeTracker() }
        val pendingTap = remember(pager) { intArrayOf(-1) }

        LaunchedEffect(pager, active) {
            swipeTracker.onTapOrExternalSync()
            if (pendingTap[0] == active) return@LaunchedEffect
            if (pager.targetPage != active || (!pager.isScrollInProgress && pager.currentPage != active)) {
                pager.animateScrollToPage(active, animationSpec = ModeSnap)
            }
        }
        LaunchedEffect(pager) {
            snapshotFlow {
                PagerSyncSnapshot(
                    isDragged = isDragged.value,
                    isScrolling = pager.isScrollInProgress,
                    targetPage = pager.targetPage,
                    settledPage = pager.settledPage,
                )
            }.collect { snap ->
                val picked = swipeTracker.onPagerState(
                    isDragged = snap.isDragged,
                    isScrolling = snap.isScrolling,
                    targetPage = snap.targetPage,
                    settledPage = snap.settledPage,
                    active = currentActive,
                    canScroll = currentCanScroll,
                )
                if (picked != null) {
                    select(modes[picked])
                }
            }
        }
        BoxWithConstraints(modifier.fillMaxWidth().height(ModeBarDefaults.Height).selectableGroup()) {
            val cell = with(LocalDensity.current) { maxOf(96.dp, widths.max().toDp() + 40.dp).coerceAtMost(maxWidth) }
            HorizontalPager(
                state = pager,
                pageSize = PageSize.Fixed(cell),
                contentPadding = PaddingValues(horizontal = (maxWidth - cell) / 2),
                userScrollEnabled = canScroll,
                overscrollEffect = null,
                flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = ModeSnap),
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }.drawWithCache {
                    val edge = (40.dp.toPx() / size.width).coerceAtMost(0.5f)
                    val mask = Brush.horizontalGradient(
                        0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent,
                    )
                    val height = maxOf(32.dp.toPx(), labelStyle.lineHeight.toPx()).coerceAtMost(size.height)
                    val radius = CornerRadius(height / 2)
                    val padding = 36.dp.toPx()
                    onDrawWithContent {
                        drawContent()
                        val label = modeLabelWidth(widths, pager.currentPage, pager.currentPageOffsetFraction)
                        val pill = Size((label + padding).coerceAtMost(size.width), height)
                        val origin = Offset(center.x - pill.width / 2, center.y - height / 2)
                        // Tint only the part of each glyph inside the pill, then put the fill behind it.
                        drawRoundRect(colors.onSecondary, origin, pill, radius, blendMode = BlendMode.SrcAtop)
                        drawRoundRect(colors.secondary, origin, pill, radius, blendMode = BlendMode.DstOver)
                        drawRect(mask, blendMode = BlendMode.DstIn)
                    }
                },
            ) { index ->
                val mode = modes[index]
                val selected = index == active
                Box(
                    Modifier.fillMaxSize().testTag("mode_${mode.id}")
                        .semantics { contentDescription = mode.label }
                        .selectable(
                            selected = selected, enabled = canScroll, role = Role.RadioButton,
                            interactionSource = null, indication = null,
                            onClick = {
                                swipeTracker.onTapOrExternalSync()
                                if (index != currentActive) {
                                    pendingTap[0] = index
                                    select(modes[index])
                                    scope.launch {
                                        try {
                                            pager.animateScrollToPage(index, animationSpec = ModeSnap)
                                        } finally {
                                            if (pendingTap[0] == index) pendingTap[0] = -1
                                        }
                                    }
                                } else if (pager.currentPage != index || pager.currentPageOffsetFraction != 0f) {
                                    scope.launch { pager.animateScrollToPage(index, animationSpec = ModeSnap) }
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        mode.label, Modifier.padding(horizontal = 16.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = labelStyle.copy(shadow = Shadow(Color.Black.copy(alpha = 0.4f), blurRadius = 4f)),
                        color = colors.primary,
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
