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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.media.gallery.lastDay
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The app's own gallery (#117): the viewer at [start] (the camera's last capture), swiping through the captures, and
 * the overview with a tab for all of them and one for the Filmchen ([filmchenTab], [filmchen]), which comes first without
 * a [start]. Clips of a Filmchen are not here but in its editor. [onSphere] shows a 360°
 * picture or panorama to look around in. [onTrash] moves captures to the system's trash or back and returns the ones that
 * moved; [inFilmchen]: a film shows it and gets a gap. [trash] is what lies there, a page of its own; [onDelete] deletes
 * some of it for good and returns the ones that are gone. Everything but the selection is saveable: back from the editor it
 * is where it was.
 */
@Composable
fun GalleryScreen(
    start: String?,
    captures: Flow<List<Capture>>,
    trash: Flow<List<Capture>>,
    filmchenTab: Boolean,
    onFilmchenTab: (Boolean) -> Unit,
    filmchen: @Composable () -> Unit,
    onClose: () -> Unit,
    onSphere: (uri: String) -> Unit,
    onTrash: suspend (uris: List<String>, trashed: Boolean) -> List<String>,
    onDelete: suspend (uris: List<String>) -> List<String>,
    inFilmchen: (uri: String) -> Boolean,
    onEditVideo: (Capture, SpeedRange?) -> Unit,
    show: String? = null, // the viewer turns to this new file, then [onShown]
    onShown: () -> Unit = {},
    scansTab: Boolean = false,
    scans: (@Composable () -> Unit)? = null,
    onScansTab: () -> Unit = {},
    enhancing: Map<String, Float> = emptyMap(),
) {
    val all by captures.collectAsStateWithLifecycle(null)
    val context = LocalContext.current
    val resources = LocalResources.current
    val resolver = context.contentResolver
    val tiles = remember { Tiles(resolver) }
    val grid = rememberLazyGridState()
    var viewing by rememberSaveable { mutableStateOf(start != null) }
    var fromOverview by rememberSaveable { mutableStateOf(false) }
    var inTrash by rememberSaveable { mutableStateOf(false) }
    // In the viewer; the overview scrolls to it once and forgets it.
    var seen by rememberSaveable { mutableStateOf(start) }
    var viewerBottomBar by remember { mutableStateOf(156.dp) }
    LaunchedEffect(show) {
        if (show == null) return@LaunchedEffect
        seen = show
        viewing = true
        inTrash = false
        onShown()
    }

    val scope = rememberCoroutineScope()
    // Here, as deleting the last one leads from the viewer to the overview.
    val snackbar = remember { SnackbarHostState() }
    // Gone from sight at once, the media store follows.
    var trashed by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(all) { all?.let { trashed = trashed.stillIn(it) } }
    // The same for the trash.
    var leaving by remember { mutableStateOf(emptySet<String>()) }
    val allTrash = if (inTrash) trash.collectAsStateWithLifecycle(null).value else null
    LaunchedEffect(allTrash) { allTrash?.let { leaving = leaving.stillIn(it) } }
    val bin = remember(allTrash, leaving) { allTrash?.filter { it.uri !in leaving } }
    val binGrid = rememberLazyGridState()
    var asking by remember { mutableStateOf(emptyList<Capture>()) }
    var sharing by remember { mutableStateOf(emptyList<Capture>()) }
    var trashing by remember { mutableStateOf(false) }
    // Brought back: the viewer turns to it, the overview scrolls there.
    var goTo by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val album = remember(all, trashed) { all?.filter { it.filmchen == null && it.uri !in trashed } }
    // One deleted elsewhere is no longer selected. None selected: no selection.
    val shown = if (inTrash) bin else album
    val selected = remember(shown, chosen) { if (chosen.isEmpty()) emptyList() else shown.orEmpty().filter { it.uri in chosen } }
    val selecting = selected.isNotEmpty() && !viewing && (inTrash || (!filmchenTab && !scansTab))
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

    fun moveToTrash(uris: List<String>) {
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

    /** Takes [uris] out of the trash, back to the album or [forGood]. */
    fun leaveTrash(uris: List<String>, forGood: Boolean) {
        if (trashing) return
        trashing = true
        leaving = leaving + uris
        chosen = emptySet()
        scope.launch {
            val gone = if (forGood) onDelete(uris) else onTrash(uris, false)
            leaving = leaving - (uris - gone.toSet()).toSet()
            // The overview shows it on the way back.
            if (!forGood) goTo = gone.firstOrNull()
            launch {
                delay(DOUBLE_TAP_MS)
                trashing = false
            }
            snackbar.currentSnackbarData?.dismiss()
            when {
                gone.size < uris.size -> snackbar.showSnackbar(resources.getString(if (forGood) R.string.gallery_trash_failed else R.string.gallery_undo_failed))
                !forGood -> snackbar.showSnackbar(resources.getQuantityString(R.plurals.gallery_restored, gone.size, gone.size))
            }
        }
    }
    val trashActions = TrashActions(busy = trashing, onRestore = { list -> leaveTrash(list.map { it.uri }, forGood = false) }, onDelete = { asking = it })
    if (asking.isNotEmpty()) {
        DeleteQuestion(asking.size, missing = remember(asking) { asking.count { inFilmchen(it.uri) } }, onDismiss = { asking = emptyList() }) {
            leaveTrash(asking.map { it.uri }, forGood = true)
            asking = emptyList()
        }
    }

    if (sharing.isNotEmpty()) Sharing(sharing) { error ->
        sharing = emptyList()
        error?.let(::say)
    }

    BackHandler {
        when {
            selecting -> chosen = emptySet()
            viewing && fromOverview -> viewing = false
            inTrash -> inTrash = false
            else -> onClose()
        }
    }
    CompositionLocalProvider(LocalEnhancing provides enhancing) {
    Box(Modifier.fillMaxSize()) {
        val open = { capture: Capture ->
            seen = capture.uri
            if (!inTrash) goTo = null
            fromOverview = true
            viewing = true
        }
        val picked = remember(selected) { selected.mapTo(HashSet()) { it.uri } }
        val selectionTop: @Composable (List<Capture>) -> Unit = { marked ->
            SelectionTop(
                count = marked.size,
                all = marked.size == shown?.size,
                onEnd = { chosen = emptySet() },
                onAll = { chosen = shown.orEmpty().mapTo(HashSet()) { it.uri } },
            )
        }
        if (!viewing && inTrash) {
            TrashPage(
                onBack = { inTrash = false },
                selection = selected.takeIf { selecting },
                selectionTop = selectionTop,
                selectionActions = { marked -> SelectionActions { trashActions.Buttons { marked } } },
            ) {
                Captures(
                    captures = bin,
                    dayOf = { it.lastDay() },
                    heading = { daysLeftText(it) },
                    empty = R.string.gallery_trash_empty,
                    tiles = tiles,
                    grid = binGrid,
                    comingFrom = seen,
                    onShown = { seen = null },
                    goTo = null,
                    onThere = {},
                    selected = picked,
                    onSelect = { chosen = it },
                    onOpen = open,
                )
            }
        } else if (!viewing) {
            Overview(
                filmchenTab = filmchenTab,
                scansTab = scansTab,
                scans = scans,
                onScansTab = onScansTab,
                onFilmchenTab = onFilmchenTab,
                onBack = onClose,
                onTrash = { inTrash = true },
                filmchen = filmchen,
                selection = selected.takeIf { selecting },
                selectionTop = selectionTop,
                selectionActions = { marked ->
                    SelectionActions {
                        Action(R.drawable.ic_gallery_share, stringResource(R.string.gallery_share)) {
                            if (marked.size > SHARE_LIMIT) {
                                say(resources.getString(R.string.gallery_share_limit, SHARE_LIMIT))
                            } else {
                                sharing = marked
                            }
                        }
                        Action(R.drawable.ic_gallery_delete, stringResource(R.string.gallery_delete), enabled = !trashing) { moveToTrash(marked.map { it.uri }) }
                    }
                },
            ) {
                Captures(
                    captures = album,
                    dayOf = { it.day() },
                    heading = { dayText(it) },
                    empty = R.string.gallery_empty,
                    tiles = tiles,
                    grid = grid,
                    comingFrom = seen,
                    onShown = { seen = null },
                    goTo = goTo,
                    onThere = { goTo = null },
                    selected = picked,
                    onSelect = { chosen = it },
                    onOpen = open,
                )
            }
        } else {
            Box(Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground)) {
                val loaded = if (inTrash) bin else all
                if (loaded != null) {
                    val first = remember { loaded.firstOrNull { it.uri == seen } }
                    val list = remember(loaded, trashed) {
                        if (inTrash) loaded else loaded.filter { first != null && it.filmchen == first.filmchen && it.uri !in trashed }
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
                            goTo = goTo.takeIf { !inTrash },
                            onThere = { goTo = null },
                            onSeen = { seen = it.uri },
                            onBack = { if (fromOverview) viewing = false else onClose() },
                            onOverview = { viewing = false },
                            onSphere = onSphere,
                            onTrash = { moveToTrash(listOf(it.uri)) },
                            trash = trashActions.takeIf { inTrash },
                            onBottomBarHeight = { viewerBottomBar = it },
                            onEditVideo = onEditVideo,
                        )
                    }
                }
            }
        }
        val above = when {
            // Over the viewer's buttons and a video's slider.
            viewing -> viewerBottomBar
            selecting -> SELECTION_ACTIONS
            else -> 0.dp
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(viewerInsets).padding(bottom = above))
    }
    }
}

/** Entries whose full picture is still being built; the gallery shows a spinner over the preview. */
internal val LocalEnhancing = staticCompositionLocalOf<Map<String, Float>> { emptyMap() }

/** Without those the media store no longer lists: should one come back, it shows. */
private fun Set<String>.stillIn(captures: List<Capture>): Set<String> = if (isEmpty()) this else captures.mapNotNullTo(HashSet()) { it.uri.takeIf(::contains) }

/** [moved] of [of] captures went to the trash, [missing] of them are now a gap in a film. */
private fun Resources.trashedText(moved: Int, of: Int, missing: Int): String {
    if (of == 1) return getString(if (missing > 0) R.string.gallery_trashed_filmchen else R.string.gallery_trashed)
    val text = if (moved < of) getString(R.string.gallery_trashed_some, moved, of) else getQuantityString(R.plurals.gallery_trashed_many, moved, moved)
    return if (missing > 0) "$text, ${getQuantityString(R.plurals.gallery_missing, missing, missing)}" else text
}

private const val DOUBLE_TAP_MS = 500L
