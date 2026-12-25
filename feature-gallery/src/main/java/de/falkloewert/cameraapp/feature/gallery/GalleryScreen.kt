package de.falkloewert.cameraapp.feature.gallery

import android.content.res.Resources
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
import androidx.compose.ui.platform.LocalResources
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
 * picture or panorama to look around in. [onTrash] moves captures to the system's trash or back and returns the ones that
 * moved; [inFilmchen]: a film shows it and gets a gap. Everything but the selection is saveable: back from the editor it
 * is where it was.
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
    onTrash: suspend (uris: List<String>, trashed: Boolean) -> List<String>,
    inFilmchen: (uri: String) -> Boolean,
) {
    val all by captures.collectAsStateWithLifecycle(null)
    val context = LocalContext.current
    val resources = LocalResources.current
    val resolver = context.contentResolver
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
    // Brought back: the viewer turns to it, the overview scrolls there.
    var goTo by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val album = remember(all, trashed) { all?.filter { it.filmchen == null && it.uri !in trashed } }
    // One deleted elsewhere is no longer selected. None selected: no selection.
    val selected = remember(album, chosen) { if (chosen.isEmpty()) emptyList() else album.orEmpty().filter { it.uri in chosen } }
    val selecting = selected.isNotEmpty() && !viewing && !filmchenTab
    fun say(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    fun bringBack(uris: List<String>) {
        trashed = trashed - uris.toSet()
        // One of many is no reason to leave what the viewer shows.
        if (!viewing || uris.size == 1) goTo = uris.firstOrNull()
    }

    fun trash(uris: List<String>) {
        if (trashing) return
        trashing = true
        trashed = trashed + uris
        chosen = emptySet()
        goTo = null
        scope.launch {
            val moved = onTrash(uris, true)
            // The next capture is under the button now, a second tap of a double tap must not take it as well.
            launch {
                delay(DOUBLE_TAP_MS)
                trashing = false
            }
            snackbar.currentSnackbarData?.dismiss()
            if (moved.size < uris.size) bringBack(uris - moved.toSet())
            if (moved.isEmpty()) {
                snackbar.showSnackbar(resources.getString(R.string.gallery_trash_failed))
                return@launch
            }
            val text = resources.trashedText(moved.size, uris.size, missing = moved.count(inFilmchen))
            val answer = snackbar.showSnackbar(text, resources.getString(R.string.gallery_undo), duration = SnackbarDuration.Long)
            if (answer != SnackbarResult.ActionPerformed) return@launch
            val back = onTrash(moved, false)
            bringBack(back)
            if (back.size < moved.size) snackbar.showSnackbar(resources.getString(R.string.gallery_undo_failed))
        }
    }

    BackHandler {
        when {
            selecting -> chosen = emptySet()
            viewing && fromOverview -> viewing = false
            else -> onClose()
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (!viewing) {
            Overview(
                filmchenTab = filmchenTab,
                onFilmchenTab = onFilmchenTab,
                onBack = onClose,
                filmchen = filmchen,
                selection = selected.takeIf { selecting },
                selectionTop = { shown ->
                    SelectionTop(
                        count = shown.size,
                        all = shown.size == album?.size,
                        onEnd = { chosen = emptySet() },
                        onAll = { chosen = album.orEmpty().mapTo(HashSet()) { it.uri } },
                    )
                },
                selectionActions = { shown ->
                    SelectionActions(
                        busy = trashing,
                        onShare = {
                            if (shown.size > SHARE_LIMIT) {
                                say(resources.getString(R.string.gallery_share_limit, SHARE_LIMIT))
                            } else if (!share(context, shown)) {
                                say(resources.getString(R.string.gallery_no_app))
                            }
                        },
                        onTrash = { trash(shown.map { it.uri }) },
                    )
                },
            ) {
                Captures(
                    captures = album,
                    tiles = tiles,
                    grid = grid,
                    comingFrom = seen,
                    onShown = { seen = null },
                    goTo = goTo,
                    onThere = { goTo = null },
                    selected = remember(selected) { selected.mapTo(HashSet()) { it.uri } },
                    onSelect = { chosen = it },
                ) {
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
                            onTrash = { trash(listOf(it.uri)) },
                        )
                    }
                }
            }
        }
        val above = when {
            // Over the viewer's buttons and a video's slider.
            viewing -> 136.dp
            selecting -> SELECTION_ACTIONS
            else -> 0.dp
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(viewerInsets).padding(bottom = above))
    }
}

/** [moved] of [of] captures went to the trash, [missing] of them are now a gap in a film. */
private fun Resources.trashedText(moved: Int, of: Int, missing: Int): String {
    if (of == 1) return getString(if (missing > 0) R.string.gallery_trashed_filmchen else R.string.gallery_trashed)
    val text = if (moved < of) getString(R.string.gallery_trashed_some, moved, of) else getQuantityString(R.plurals.gallery_trashed_many, moved, moved)
    return if (missing > 0) "$text, ${getQuantityString(R.plurals.gallery_missing, missing, missing)}" else text
}

private const val DOUBLE_TAP_MS = 500L
