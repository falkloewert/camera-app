package de.falkloewert.cameraapp.feature.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.flow.Flow

/** The Filmchen a clip belongs to: its [folder] and the [name] the user knows. */
data class ClipFilmchen(val folder: String, val name: String)

/**
 * The app's own gallery (#117): the viewer at [start] (the camera's last capture), swiping through the captures, and
 * the overview with a tab for all of them and one for the Filmchen ([filmchenTab], [filmchen]), which comes first without
 * a [start]. A Filmchen clip stays among the clips of its Filmchen; [filmchenOf] knows it, null for a clip no Filmchen
 * uses any more. [filmchen] marks the Filmchen of the clip shown last ([ClipFilmchen.folder]). [onSphere] shows a 360°
 * picture or panorama to look around in. Everything is saveable: back from the editor it is where it was.
 */
@Composable
fun GalleryScreen(
    start: String?,
    captures: Flow<List<Capture>>,
    filmchenOf: @Composable (uri: String) -> ClipFilmchen?,
    filmchenTab: Boolean,
    onFilmchenTab: (Boolean) -> Unit,
    filmchen: @Composable (highlight: String?) -> Unit,
    onClose: () -> Unit,
    onEditFilmchen: (folder: String) -> Unit,
    onSphere: (uri: String) -> Unit,
) {
    val all by captures.collectAsStateWithLifecycle(null)
    val resolver = LocalContext.current.contentResolver
    val tiles = remember { Tiles(resolver) }
    val grid = rememberLazyGridState()
    var viewing by rememberSaveable { mutableStateOf(start != null) }
    var fromOverview by rememberSaveable { mutableStateOf(false) }
    // In the viewer; the overview scrolls to it once and forgets it.
    var seen by rememberSaveable { mutableStateOf(start) }
    var highlight by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler { if (viewing && fromOverview) viewing = false else onClose() }
    if (!viewing) {
        val album = remember(all) { all?.filter { it.filmchen == null } }
        Overview(
            filmchenTab = filmchenTab,
            onFilmchenTab = onFilmchenTab,
            onBack = onClose,
            filmchen = { filmchen(highlight) },
        ) {
            Captures(album, tiles, grid, comingFrom = seen, onShown = { seen = null }) {
                seen = it.uri
                fromOverview = true
                viewing = true
            }
        }
        return
    }
    Box(Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground)) {
        val loaded = all
        if (loaded != null) {
            val first = remember { loaded.firstOrNull { it.uri == seen } }
            val list = remember(loaded) { loaded.filter { first != null && it.filmchen == first.filmchen } }
            if (first == null || list.isEmpty()) {
                // Deleted elsewhere, or not visible to the app.
                LaunchedEffect(Unit) { viewing = false }
            } else {
                Viewer(
                    first = first,
                    captures = list,
                    tiles = tiles,
                    filmchenOf = filmchenOf,
                    onSeen = { seen = it.uri },
                    onBack = { if (fromOverview) viewing = false else onClose() },
                    onOverview = { folder ->
                        highlight = folder
                        viewing = false
                    },
                    onEditFilmchen = onEditFilmchen,
                    onSphere = onSphere,
                )
            }
        }
    }
}
