package de.falkloewert.cameraapp.feature.gallery

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.LOCKED_ALPHA
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.TAP_MS
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * The gallery's page with its two tabs: the [captures] and the [filmchen], which bring their own list. While there is a
 * [selection] its [selectionTop] takes the title's place and [selectionActions] lie over the lower end, the tabs wait.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Overview(
    filmchenTab: Boolean,
    scansTab: Boolean,
    scans: (@Composable () -> Unit)?,
    onScansTab: () -> Unit,
    onFilmchenTab: (Boolean) -> Unit,
    onBack: () -> Unit,
    onTrash: () -> Unit,
    filmchen: @Composable () -> Unit,
    selection: List<Capture>?,
    selectionTop: @Composable (List<Capture>) -> Unit,
    selectionActions: @Composable (List<Capture>) -> Unit,
    captures: @Composable () -> Unit,
) {
    val tab = if (scansTab) 2 else if (filmchenTab) 1 else 0
    val selecting = selection != null
    // Each tab keeps where it was scrolled to.
    val tabs = rememberSaveableStateHolder()
    Scaffold(
        topBar = {
            Column {
                Box {
                    Locked(selecting) {
                        TopAppBar(
                            title = { Text(stringResource(R.string.gallery_title)) },
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(painterResource(R.drawable.ic_gallery_back), contentDescription = stringResource(R.string.gallery_back))
                                }
                            },
                            // The Filmchen have their own trash in their list.
                            actions = { if (tab == 0) TrashMenu(onTrash) },
                        )
                    }
                    FadeAway(selection) { selectionTop(it) }
                }
                val waiting by animateFloatAsState(if (selecting) LOCKED_ALPHA else 1f, tween(FADE_MS), label = "tabs")
                PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.graphicsLayer { alpha = waiting }) {
                    Tab(
                        selected = tab == 0,
                        onClick = { onFilmchenTab(false) },
                        enabled = !selecting,
                        text = { Text(stringResource(R.string.gallery_tab_captures)) },
                    )
                    Tab(
                        selected = filmchenTab,
                        onClick = { onFilmchenTab(true) },
                        enabled = !selecting,
                        text = { Text(stringResource(R.string.gallery_tab_filmchen)) },
                    )
                    if (scans != null) Tab(
                        selected = scansTab,
                        onClick = onScansTab,
                        enabled = !selecting,
                        text = { Text(stringResource(R.string.gallery_tab_scans)) },
                    )
                }
            }
        },
    ) { padding ->
        val top = PaddingValues(top = padding.calculateTopPadding())
        Box(Modifier.fillMaxSize().padding(top).consumeWindowInsets(top)) {
            tabs.SaveableStateProvider(tab) {
                when {
                    scansTab && scans != null -> scans()
                    filmchenTab -> filmchen()
                    else -> captures()
                }
            }
            FadeAway(selection, Modifier.align(Alignment.BottomCenter)) { selectionActions(it) }
        }
    }
}

@Composable
private fun TrashMenu(onTrash: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) {
            Icon(painterResource(R.drawable.ic_gallery_more), contentDescription = stringResource(R.string.gallery_more))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.gallery_trash)) }, onClick = {
                menu = false
                onTrash()
            })
        }
    }
}

/**
 * The [captures], one group per [dayOf] them with its [heading], in their order. [comingFrom] was open in the viewer: the grid shows it, then [onShown].
 * [goTo] is one just brought back: shown once it is there, then [onThere]. Holding one selects ([selected], [onSelect]),
 * drawing the finger on takes all up to it along; while any is selected a tap adds or takes away.
 */
@Composable
internal fun Captures(
    captures: List<Capture>?,
    dayOf: (Capture) -> LocalDate,
    heading: @Composable (LocalDate) -> String,
    @StringRes empty: Int,
    tiles: Tiles,
    grid: LazyGridState,
    comingFrom: String?,
    onShown: () -> Unit,
    goTo: String?,
    onThere: () -> Unit,
    selected: Set<String>,
    onSelect: (Set<String>) -> Unit,
    onOpen: (Capture) -> Unit,
) {
    if (captures == null) return
    if (captures.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(empty), style = MaterialTheme.typography.bodyLarge)
        }
        return
    }
    val days = remember(captures) { captures.groupBy(dayOf) }
    val order = remember(days) { GridOrder(days) }
    suspend fun show(uri: String): Boolean {
        val index = order.rowOf(uri)
        if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == uri }) grid.scrollToItem(index)
        return index >= 0
    }
    LaunchedEffect(comingFrom) {
        if (comingFrom == null) return@LaunchedEffect
        show(comingFrom)
        onShown()
    }
    LaunchedEffect(goTo, order) {
        if (goTo == null) return@LaunchedEffect
        // Laid out with it, so one in sight does not move.
        withFrameNanos { }
        if (show(goTo)) onThere()
    }

    val haptic = LocalHapticFeedback.current
    val selecting = selected.isNotEmpty()
    val marks = animateFloatAsState(if (selecting) 1f else 0f, tween(FADE_MS), label = "marks")
    val marked by remember { derivedStateOf { marks.value > 0f } }
    var drawn by remember { mutableStateOf<Drawn?>(null) }
    fun toggle(uris: List<String>) = onSelect(if (selected.containsAll(uris)) selected - uris.toSet() else selected + uris)
    val system = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(TILE_MIN),
        state = grid,
        modifier = Modifier.holdToSelect(
            grid,
            covered = system + SELECTION_ACTIONS,
            onHold = { key ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                drawn = Drawn(key, key, selected)
                order.between(key, key)?.let { onSelect(selected + it) }
            },
            onReach = { key ->
                drawn?.takeIf { it.to != key }?.let { was ->
                    drawn = was.copy(to = key)
                    order.between(was.from, key)?.let { onSelect(was.before + it) }
                }
            },
        ),
        contentPadding = PaddingValues(bottom = system + 24.dp + if (selecting) SELECTION_ACTIONS else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(GAP),
        verticalArrangement = Arrangement.spacedBy(GAP),
    ) {
        days.forEach { (day, list) ->
            item(key = day.toString(), span = { GridItemSpan(maxLineSpan) }, contentType = "day") {
                val uris = remember(list) { list.map { it.uri } }
                Heading(heading(day), selecting, selected = selecting && selected.containsAll(uris), marks, marked) { toggle(uris) }
            }
            items(list, key = { it.uri }, contentType = { "tile" }) {
                Tile(it, tiles, selecting, selected = it.uri in selected, marks, marked, onSelect = { toggle(listOf(it.uri)) }) { onOpen(it) }
            }
        }
    }
}

/** The finger holding [from] is at [to]; [before] was selected already. */
private data class Drawn(val from: String, val to: String, val before: Set<String>)

/** The same height with and without its mark. */
@Composable
private fun Heading(text: String, selecting: Boolean, selected: Boolean, marks: State<Float>, marked: Boolean, onSelect: () -> Unit) {
    val selectLabel = stringResource(R.string.gallery_select_day)
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (selecting) {
                    Modifier.toggleable(selected, role = Role.Checkbox) { onSelect() }
                } else {
                    Modifier.semantics(mergeDescendants = true) {
                        onLongClick(selectLabel) {
                            onSelect()
                            true
                        }
                    }
                },
            )
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { heading() })
        if (marked) SelectionMark(selected, Modifier.graphicsLayer { alpha = marks.value })
    }
}

@Composable
private fun Tile(
    capture: Capture,
    tiles: Tiles,
    selecting: Boolean,
    selected: Boolean,
    marks: State<Float>,
    marked: Boolean,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
) {
    val enhancingProgress = LocalEnhancing.current[capture.uri]
    val enhancing = enhancingProgress != null
    val picture by produceState(if (enhancing) tiles.cached(capture.uri) else null, capture.uri, enhancing) {
        if (!enhancing) tiles.invalidate(capture.uri)
        if (value == null) value = tiles.load(capture.uri.toUri())
    }
    val context = LocalContext.current
    // As long as it plays in the viewer, like the clock there.
    val lengthMs by produceState(capture.durationMs, capture) {
        value = capture.readChosenRange(context)?.let { it.playedMs(it.durationMs) } ?: capture.durationMs
    }
    val description = capture.description()
    val selectLabel = stringResource(R.string.gallery_select)
    val inset by animateDpAsState(if (selected) 10.dp else 0.dp, tween(TAP_MS), label = "inset")
    Box(
        Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(
                if (selecting) {
                    Modifier.toggleable(selected, role = Role.Checkbox) { onSelect() }
                } else {
                    Modifier.clickable(onClickLabel = stringResource(R.string.gallery_open), onClick = onOpen)
                },
            )
            .semantics {
                contentDescription = description
                // Holding itself is the grid's, this is for TalkBack.
                if (!selecting) {
                    onLongClick(selectLabel) {
                        onSelect()
                        true
                    }
                }
            },
    ) {
        picture?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().padding(inset))
        }
        if (enhancing) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    Text(
                        "${((enhancingProgress ?: 0f) * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
        }
        if (marked) SelectionMark(selected, Modifier.align(Alignment.TopStart).padding(6.dp).graphicsLayer { alpha = marks.value })
        val badge = when {
            capture.slowMotion -> CoreUiR.drawable.ic_shutter_slow_motion
            capture.timeLapse -> CoreUiR.drawable.ic_shutter_time_lapse
            !capture.photo -> R.drawable.ic_gallery_play
            capture.sphere -> R.drawable.ic_gallery_sphere
            capture.panorama -> R.drawable.ic_gallery_panorama
            else -> null
        }
        if (badge != null) {
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(CameraChromeColors.overlayContainer, MaterialTheme.shapes.small)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(painterResource(badge), contentDescription = null, tint = CameraChromeColors.primaryGlyph, modifier = Modifier.size(14.dp))
                if (!capture.photo) {
                    Text(durationText(lengthMs), style = MaterialTheme.typography.labelSmall, color = CameraChromeColors.primaryGlyph)
                }
            }
        }
    }
}

/** What TalkBack reads: "Video, Heute 16:40". */
@Composable
internal fun Capture.description(): String = stringResource(
    when {
        slowMotion -> R.string.gallery_slow_motion_video
        timeLapse -> R.string.gallery_time_lapse_video
        !photo -> R.string.gallery_video
        sphere -> R.string.gallery_sphere
        panorama -> R.string.gallery_panorama
        else -> R.string.gallery_photo
    },
    "${dayText(day())} ${timeText(this)}",
)

/** Three columns on a phone. */
private val TILE_MIN = 112.dp
private val GAP = 2.dp
