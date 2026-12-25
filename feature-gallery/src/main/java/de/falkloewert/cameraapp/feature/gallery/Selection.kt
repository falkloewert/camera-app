package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import java.time.LocalDate

/** The overview's grid in reading order: every day's heading, then its captures. Knows them by the keys of the grid. */
internal class GridOrder(days: Map<LocalDate, List<Capture>>) {
    private val byHeading = days.entries.associate { (day, captures) -> day.toString() to captures.map { it.uri } }
    private val keys = byHeading.flatMap { (heading, uris) -> listOf(heading) + uris }

    private fun indexOf(key: String) = keys.indexOf(key)

    /** Where to scroll to see [uri]: the first of a day comes with its heading. Negative if it is not there. */
    fun rowOf(uri: String): Int = indexOf(uri).let { if (it > 0 && keys[it - 1] in byHeading) it - 1 else it }

    /**
     * What a finger holding [from] and drawn to [to] selects: all captures between them, both included. A heading stands
     * for its whole day where the finger started, else for nothing itself. Null if one of them is gone meanwhile.
     */
    fun between(from: String, to: String): Set<String>? {
        val start = indexOf(from)
        val end = indexOf(to)
        if (start < 0 || end < 0) return null
        val passed = keys.subList(minOf(start, end), maxOf(start, end) + 1).filter { it !in byHeading }
        return (byHeading[from].orEmpty() + passed).toSet()
    }
}

/** Something in the grid and where it is on screen. */
internal class Cell(val key: String, val bounds: Rect)

/** The cell under [at]; else, in a gap, beside or beyond the cells, the last one before it in reading order. */
internal fun List<Cell>.nearest(at: Offset): String? =
    (lastOrNull { it.bounds.top <= at.y && (it.bounds.bottom <= at.y || it.bounds.left <= at.x) } ?: firstOrNull())?.key

/** How fast to scroll with the finger at [y] in a list [height] high, -1 to 1: only within [edge] of an end, faster towards it. */
internal fun edgeSpeed(y: Float, height: Float, edge: Float): Float = when {
    y < edge -> -((edge - y) / edge).coerceAtMost(1f)
    y > height - edge -> ((y - height + edge) / edge).coerceAtMost(1f)
    else -> 0f
}

private fun LazyGridState.cells() = layoutInfo.visibleItemsInfo.map { Cell(it.key as String, Rect(it.offset.toOffset(), it.size.toSize())) }

/**
 * Holding a cell calls [onHold], drawing the finger on without lifting it [onReach] with the cell it is at, over and over; near an
 * end of the grid it scrolls on. [covered] is what lies over the grid's lower end meanwhile. Sees every touch before the
 * cells and the scrolling do: until the finger has held it only watches, from then on the touch is its own.
 */
@Composable
internal fun Modifier.holdToSelect(grid: LazyGridState, covered: Dp, onHold: (String) -> Unit, onReach: (String) -> Unit): Modifier {
    val hold by rememberUpdatedState(onHold)
    val reach by rememberUpdatedState(onReach)
    val density = LocalDensity.current
    val edge = with(density) { EDGE.toPx() }
    val fastest = with(density) { FASTEST.toPx() }
    val hidden = with(density) { covered.toPx() }
    // Where the finger is, once it moves after holding: a cell at the edge can be held without scrolling away.
    var finger by remember { mutableStateOf<Offset?>(null) }
    val drawing by remember { derivedStateOf { finger != null } }
    LaunchedEffect(drawing, hidden) {
        if (!drawing) return@LaunchedEffect
        var before = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val at = finger ?: break
            val speed = edgeSpeed(at.y, grid.layoutInfo.viewportSize.height - hidden, edge)
            if (speed != 0f && grid.scrollBy(speed * fastest * (now - before) / 1e9f) != 0f) grid.cells().nearest(at)?.let(reach)
            before = now
        }
    }
    return pointerInput(grid) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // This touch stops a rolling grid, nothing more.
            if (grid.isScrollInProgress) return@awaitEachGesture
            val left = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                } while (change != null && change.pressed && event.changes.size == 1 && (change.position - down.position).getDistance() <= viewConfiguration.touchSlop)
            }
            if (left != null) return@awaitEachGesture
            val held = grid.cells().firstOrNull { it.bounds.contains(down.position) } ?: return@awaitEachGesture
            hold(held.key)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change != null && (finger != null || (change.position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                        finger = change.position
                        grid.cells().nearest(change.position)?.let(reach)
                    }
                } while (change != null && change.pressed)
            } finally {
                finger = null
            }
        }
    }
}

/** In place of the title while captures are selected, and as high, so nothing moves under the finger. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTop(count: Int, all: Boolean, onEnd: () -> Unit, onAll: () -> Unit) {
    val spoken = pluralStringResource(R.plurals.gallery_selected, count, count)
    TopAppBar(
        title = { Text(spoken, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
        navigationIcon = {
            IconButton(onClick = onEnd) {
                Icon(painterResource(R.drawable.ic_gallery_close), contentDescription = stringResource(R.string.gallery_selection_end))
            }
        },
        actions = {
            IconButton(onClick = onAll, enabled = !all) {
                Icon(painterResource(R.drawable.ic_gallery_select_all), contentDescription = stringResource(R.string.gallery_select_all))
            }
        },
    )
}

/** What to do with the selected captures. */
@Composable
internal fun SelectionActions(busy: Boolean, onShare: () -> Unit, onTrash: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        Action(R.drawable.ic_gallery_share, stringResource(R.string.gallery_share), onClick = onShare)
        Action(R.drawable.ic_gallery_delete, stringResource(R.string.gallery_delete), enabled = !busy, onClick = onTrash)
    }
}

/** Selected or not, on a tile or a day's heading. */
@Composable
internal fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(24.dp)
            .background(if (selected) MaterialTheme.colorScheme.primary else CameraChromeColors.overlayContainer, CircleShape)
            .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(painterResource(R.drawable.ic_gallery_check), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
        }
    }
}

/** The height of [SelectionActions] without the system's bar. */
internal val SELECTION_ACTIONS = 72.dp

/** This close to an end of the grid it scrolls on, at most this far in a second. */
private val EDGE = 72.dp
private val FASTEST = 1400.dp
