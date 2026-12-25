package de.falkloewert.cameraapp.feature.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The app's own gallery (#117): the viewer at [start] (the camera's last capture), swiping through the captures, and
 * the overview with a tab for all of them and one for the Filmchen ([filmchenTab], [filmchen]), which comes first without
 * a [start]. Clips of a Filmchen are not here but in its editor. [onSphere] shows a 360°
 * picture or panorama to look around in. [onTrash] moves a capture to the system's trash or back and says if it worked;
 * [inFilmchen]: a film shows it and gets a gap. Everything is saveable: back from the editor it is where it was.
 */
@Composable
fun GalleryScreen(
    start: String?,
    captures: Flow<List<Capture>>,
    filmchenTab: Boolean,
    onFilmchenTab: (Boolean) -> Unit,
    filmchen: @Composable () -> Unit,
    onClose: () -> Unit,
    onSphere: (uri: String) -> Unit,
    onTrash: suspend (uri: String, trashed: Boolean) -> Boolean,
    inFilmchen: (uri: String) -> Boolean,
) {
    val all by captures.collectAsStateWithLifecycle(null)
    val resolver = LocalContext.current.contentResolver
    val tiles = remember { Tiles(resolver) }
    val grid = rememberLazyGridState()
    var viewing by rememberSaveable { mutableStateOf(start != null) }
    var fromOverview by rememberSaveable { mutableStateOf(false) }
    // In the viewer; the overview scrolls to it once and forgets it.
    var seen by rememberSaveable { mutableStateOf(start) }

    val scope = rememberCoroutineScope()
    // Here, as deleting the last one leads from the viewer to the overview.
    val snackbar = remember { SnackbarHostState() }
    // Gone from sight at once, the media store follows.
    var trashed by remember { mutableStateOf(emptySet<String>()) }
    var trashing by remember { mutableStateOf(false) }
    // Brought back while the viewer is open.
    var goTo by remember { mutableStateOf<String?>(null) }
    val trashedText = stringResource(R.string.gallery_trashed)
    val trashedInFilmchen = stringResource(R.string.gallery_trashed_filmchen)
    val undo = stringResource(R.string.gallery_undo)
    val trashFailed = stringResource(R.string.gallery_trash_failed)
    val undoFailed = stringResource(R.string.gallery_undo_failed)
    fun bringBack(uri: String) {
        trashed = trashed - uri
        if (viewing) goTo = uri
    }

    fun trash(uri: String) {
        if (trashing) return
        trashing = true
        trashed = trashed + uri
        goTo = null
        scope.launch {
            val done = onTrash(uri, true)
            // The next capture is under the button now, a second tap of a double tap must not take it as well.
            launch {
                delay(DOUBLE_TAP_MS)
                trashing = false
            }
            snackbar.currentSnackbarData?.dismiss()
            if (!done) {
                bringBack(uri)
                snackbar.showSnackbar(trashFailed)
                return@launch
            }
            val answer = snackbar.showSnackbar(if (inFilmchen(uri)) trashedInFilmchen else trashedText, undo, duration = SnackbarDuration.Long)
            if (answer != SnackbarResult.ActionPerformed) return@launch
            if (onTrash(uri, false)) bringBack(uri) else snackbar.showSnackbar(undoFailed)
        }
    }

    BackHandler { if (viewing && fromOverview) viewing = false else onClose() }
    Box(Modifier.fillMaxSize()) {
        if (!viewing) {
            val album = remember(all, trashed) { all?.filter { it.filmchen == null && it.uri !in trashed } }
            Overview(
                filmchenTab = filmchenTab,
                onFilmchenTab = onFilmchenTab,
                onBack = onClose,
                filmchen = filmchen,
            ) {
                Captures(album, tiles, grid, comingFrom = seen, onShown = { seen = null }) {
                    seen = it.uri
                    goTo = null
                    fromOverview = true
                    viewing = true
                }
            }
        } else {
            Box(Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground)) {
                val loaded = all
                if (loaded != null) {
                    val first = remember { loaded.firstOrNull { it.uri == seen } }
                    val list = remember(loaded, trashed) {
                        loaded.filter { first != null && it.filmchen == first.filmchen && it.uri !in trashed }
                    }
                    if (first == null || list.isEmpty()) {
                        // Deleted, or not visible to the app.
                        LaunchedEffect(Unit) { viewing = false }
                    } else {
                        Viewer(
                            first = first,
                            captures = list,
                            tiles = tiles,
                            snackbar = snackbar,
                            goTo = goTo,
                            onThere = { goTo = null },
                            onSeen = { seen = it.uri },
                            onBack = { if (fromOverview) viewing = false else onClose() },
                            onOverview = { viewing = false },
                            onSphere = onSphere,
                            onTrash = { trash(it.uri) },
                        )
                    }
                }
            }
        }
        // Over the viewer's buttons and a video's slider.
        val above = if (viewing) 136.dp else 0.dp
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(viewerInsets).padding(bottom = above))
    }
}

private const val DOUBLE_TAP_MS = 500L
