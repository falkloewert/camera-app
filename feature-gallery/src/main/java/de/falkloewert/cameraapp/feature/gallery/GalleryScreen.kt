package de.falkloewert.cameraapp.feature.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.flow.Flow

/** The Filmchen a clip belongs to: its [folder] and the [name] the user knows. */
data class ClipFilmchen(val folder: String, val name: String)

/** One opening of the viewer at [uri]; not a value, so opening the same capture again starts anew. */
private class Opened(val uri: String, val fromOverview: Boolean)

/**
 * The app's own gallery (#117): the viewer at [start] (the camera's last capture), swiping through the captures, and
 * the overview of all of them, which comes first without a [start]. A Filmchen clip stays among the clips of its Filmchen
 * and leads to [onFilmchen] instead of the overview; [filmchenOf] knows it, null for a clip no Filmchen uses any more.
 * [onSphere] shows a 360° picture to look around in.
 */
@Composable
fun GalleryScreen(
    start: String?,
    captures: Flow<List<Capture>>,
    filmchenOf: @Composable (uri: String) -> ClipFilmchen?,
    onClose: () -> Unit,
    onFilmchen: (folder: String) -> Unit,
    onEditFilmchen: (folder: String) -> Unit,
    onSphere: (uri: String) -> Unit,
) {
    val all by captures.collectAsStateWithLifecycle(null)
    val resolver = LocalContext.current.contentResolver
    val tiles = remember { Tiles(resolver) }
    val grid = rememberLazyGridState()
    var opened by remember { mutableStateOf(start?.let { Opened(it, fromOverview = false) }) }
    var lastSeen by remember { mutableStateOf<String?>(null) }

    val viewing = opened
    BackHandler { if (viewing?.fromOverview == true) opened = null else onClose() }
    if (viewing == null) {
        val album = remember(all) { all?.filter { it.filmchen == null } }
        Overview(album, tiles, grid, lastSeen, onBack = onClose, onOpen = { opened = Opened(it.uri, fromOverview = true) })
        return
    }
    Box(Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground)) {
        val loaded = all
        if (loaded != null) key(viewing) {
            val first = remember { loaded.firstOrNull { it.uri == viewing.uri } }
            val list = remember(loaded) { loaded.filter { first != null && it.filmchen == first.filmchen } }
            if (first == null || list.isEmpty()) {
                // Deleted elsewhere, or not visible to the app.
                LaunchedEffect(Unit) { opened = null }
            } else {
                Viewer(
                    first = first,
                    captures = list,
                    tiles = tiles,
                    filmchenOf = filmchenOf,
                    onSeen = { lastSeen = it.uri },
                    onBack = { if (viewing.fromOverview) opened = null else onClose() },
                    onOverview = { folder -> if (folder != null) onFilmchen(folder) else opened = null },
                    onEditFilmchen = onEditFilmchen,
                    onSphere = onSphere,
                )
            }
        }
    }
}
