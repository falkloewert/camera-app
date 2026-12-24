package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
    const val MODE_LONG_EXPOSURE = "long_exposure"
    const val MODE_VIDEO = "video"
    const val MODE_SLOW_MOTION = "slow_motion"
    const val MODE_TIME_LAPSE = "time_lapse"

    val DefaultPhotoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_PHOTO, label = "Foto"),
        CameraModeItem(id = MODE_NIGHT, label = "Nacht"),
        CameraModeItem(id = MODE_ASTRO, label = "Astro"),
        CameraModeItem(id = MODE_LONG_EXPOSURE, label = "Langzeitbelichtung"),
    )

    val DefaultVideoModes: List<CameraModeItem> = listOf(
        CameraModeItem(id = MODE_VIDEO, label = "Video"),
        CameraModeItem(id = MODE_SLOW_MOTION, label = "Zeitlupe"),
        CameraModeItem(id = MODE_TIME_LAPSE, label = "Zeitraffer"),
    )
}

/** Between two labels, whatever their length. Measured from Google Camera. */
private val LabelGap = 42.dp

private val ModeSnap = tween<Float>(300, easing = CubicBezierEasing(0.2f, 0f, 0.2f, 1f))

/** Pager flips the sign of the offset when the next page becomes the nearest one. */
internal fun modeLabelWidth(widths: List<Int>, page: Int, offset: Float): Float {
    val neighbour = if (offset >= 0f) page + 1 else page - 1
    val current = widths[page]
    return lerp(current.toFloat(), widths.getOrElse(neighbour) { current }.toFloat(), kotlin.math.abs(offset))
}

/** Middles of the labels on one strip with the same [gap] between all of them. */
internal fun modeLabelCenters(widths: List<Int>, gap: Float): List<Float> {
    var left = 0f
    return widths.map { width -> (left + width / 2f).also { left += width + gap } }
}

/** Where label [index] sits relative to the middle of the bar. */
internal fun modeLabelPosition(centers: List<Float>, index: Int, page: Int, offset: Float): Float {
    val neighbour = if (offset >= 0f) page + 1 else page - 1
    val current = centers[page]
    return centers[index] - lerp(current, centers.getOrElse(neighbour) { current }, kotlin.math.abs(offset))
}

/** Only the camera can confirm a selection. A tap never moves the pager on its own. */
internal class ModeBarSelection(
    private val active: () -> Int,
    private val select: (Int) -> Unit,
) {
    private var syncingTo: Int? = null

    fun onTap(page: Int) {
        if (page != active()) select(page)
    }

    suspend fun syncToActive(animate: suspend (Int) -> Unit) {
        val target = active()
        syncingTo = target
        try {
            animate(target)
        } finally {
            if (syncingTo == target) syncingTo = null
        }
    }

    /** A null page means motion is still in progress, including a fling or TalkBack action. */
    suspend fun onPagerState(
        page: Int?,
        enabled: Boolean,
        awaitUpdate: suspend () -> Unit,
        snapBack: () -> Unit,
    ) {
        if (page == null || syncingTo != null || page == active()) return
        if (enabled) {
            select(page)
            awaitUpdate()
        }
        if (page != active()) snapBack()
    }
}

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
        val canScroll = enabled && modes.size > 1
        val currentActive by rememberUpdatedState(active)
        val currentCanScroll by rememberUpdatedState(canScroll)
        val selection = remember(pager) {
            ModeBarSelection(active = { currentActive }, select = { select(modes[it]) })
        }

        LaunchedEffect(pager, active) {
            // A new gesture may cancel the animation. Keep the observer alive in its parent.
            fun sync() {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    selection.syncToActive { pager.animateScrollToPage(it, animationSpec = ModeSnap) }
                }
            }
            if (pager.isScrollInProgress || pager.currentPage != active || pager.currentPageOffsetFraction != 0f) {
                sync()
            }
            // One emission per settle. New motion cancels the rejection check, as does a new active mode.
            snapshotFlow { if (pager.isScrollInProgress) null else pager.settledPage }
                .collectLatest { page ->
                    selection.onPagerState(
                        page = page,
                        enabled = currentCanScroll,
                        awaitUpdate = { repeat(2) { withFrameNanos { } } },
                        snapBack = {
                            if (!pager.isScrollInProgress && pager.settledPage == page) sync()
                        },
                    )
                }
        }
        BoxWithConstraints(modifier.fillMaxWidth().height(ModeBarDefaults.Height).selectableGroup()) {
            val density = LocalDensity.current
            val centers = remember(widths, density) { modeLabelCenters(widths, with(density) { LabelGap.toPx() }) }
            // Pages are all as wide as the average step, so the strip follows the finger. Each label is then moved to its place.
            val pitch = if (modes.size > 1) (centers.last() - centers.first()) / (modes.size - 1) else widths.first().toFloat()
            val cell = with(density) { pitch.roundToInt().toDp() }.coerceAtMost(maxWidth)
            HorizontalPager(
                state = pager,
                pageSize = PageSize.Fixed(cell),
                contentPadding = PaddingValues(horizontal = (maxWidth - cell) / 2),
                // Moved labels may be visible although their page is not.
                beyondViewportPageCount = modes.size,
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
                    Modifier.fillMaxSize().wrapContentWidth(unbounded = true)
                        .graphicsLayer {
                            val page = index - pager.currentPage - pager.currentPageOffsetFraction
                            translationX = modeLabelPosition(centers, index, pager.currentPage, pager.currentPageOffsetFraction) -
                                page * cell.roundToPx()
                        }
                        .testTag("mode_${mode.id}")
                        .semantics { contentDescription = mode.label }
                        .selectable(
                            selected = selected, enabled = canScroll, role = Role.RadioButton,
                            interactionSource = null, indication = null,
                            onClick = { selection.onTap(index) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        // The gap belongs to the touch targets, half to each side.
                        mode.label, Modifier.padding(horizontal = LabelGap / 2),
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
