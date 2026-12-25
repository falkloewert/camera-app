package de.falkloewert.cameraapp.feature.gallery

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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors

/** The gallery's page with its two tabs: the [captures] and the [filmchen], which bring their own list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Overview(
    filmchenTab: Boolean,
    onFilmchenTab: (Boolean) -> Unit,
    onBack: () -> Unit,
    filmchen: @Composable () -> Unit,
    captures: @Composable () -> Unit,
) {
    // Each tab keeps where it was scrolled to.
    val tabs = rememberSaveableStateHolder()
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.gallery_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(painterResource(R.drawable.ic_gallery_back), contentDescription = stringResource(R.string.gallery_back))
                        }
                    },
                )
                PrimaryTabRow(selectedTabIndex = if (filmchenTab) 1 else 0) {
                    Tab(selected = !filmchenTab, onClick = { onFilmchenTab(false) }, text = { Text(stringResource(R.string.gallery_tab_captures)) })
                    Tab(selected = filmchenTab, onClick = { onFilmchenTab(true) }, text = { Text(stringResource(R.string.gallery_tab_filmchen)) })
                }
            }
        },
    ) { padding ->
        val top = PaddingValues(top = padding.calculateTopPadding())
        Box(Modifier.fillMaxSize().padding(top).consumeWindowInsets(top)) {
            tabs.SaveableStateProvider(filmchenTab) { if (filmchenTab) filmchen() else captures() }
        }
    }
}

/** All captures in the album by day, newest first. [comingFrom] was open in the viewer: the grid shows it, then [onShown]. */
@Composable
internal fun Captures(
    captures: List<Capture>?,
    tiles: Tiles,
    grid: LazyGridState,
    comingFrom: String?,
    onShown: () -> Unit,
    onOpen: (Capture) -> Unit,
) {
    if (captures == null) return
    if (captures.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.gallery_empty), style = MaterialTheme.typography.bodyLarge)
        }
        return
    }
    val days = remember(captures) { captures.byDay() }
    LaunchedEffect(comingFrom) {
        if (comingFrom == null) return@LaunchedEffect
        // Every day has a heading before its tiles.
        var index = 0
        for (day in days.values) {
            val at = day.indexOfFirst { it.uri == comingFrom }
            if (at >= 0) {
                if (grid.layoutInfo.visibleItemsInfo.none { it.key == comingFrom }) grid.scrollToItem(index + 1 + at)
                break
            }
            index += 1 + day.size
        }
        onShown()
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(TILE_MIN),
        state = grid,
        contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(GAP),
        verticalArrangement = Arrangement.spacedBy(GAP),
    ) {
        days.forEach { (day, list) ->
            item(key = day.toString(), span = { GridItemSpan(maxLineSpan) }, contentType = "day") {
                Text(
                    dayText(day),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp).semantics { heading() },
                )
            }
            items(list, key = { it.uri }, contentType = { "tile" }) { Tile(it, tiles) { onOpen(it) } }
        }
    }
}

@Composable
private fun Tile(capture: Capture, tiles: Tiles, onClick: () -> Unit) {
    val picture by produceState(tiles.cached(capture.uri), capture.uri) { if (value == null) value = tiles.load(capture.uri.toUri()) }
    val description = capture.description()
    Box(
        Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClickLabel = stringResource(R.string.gallery_open), onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        picture?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        val badge = when {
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
                    Text(durationText(capture.durationMs), style = MaterialTheme.typography.labelSmall, color = CameraChromeColors.primaryGlyph)
                }
            }
        }
    }
}

/** What TalkBack reads: "Video, Heute 16:40". */
@Composable
internal fun Capture.description(): String = stringResource(
    when {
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
