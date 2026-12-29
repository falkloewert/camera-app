package de.falkloewert.cameraapp.feature.gallery

import android.content.pm.ActivityInfo
import android.view.WindowInsets as SystemInsets
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * [captures] one at a time over the whole screen, first [first]. Swiping sideways goes on, swiping down or back leaves,
 * a tap takes the controls away and back. [goTo]: a capture to turn to once it is among them, then [onThere].
 * [trash]: they lie in the trash, that is all to do with them. Turns with the phone, unlike the rest of the app.
 */
@Composable
internal fun Viewer(
    first: Capture,
    captures: List<Capture>,
    tiles: Tiles,
    snackbar: SnackbarHostState,
    goTo: String?,
    onThere: () -> Unit,
    onSeen: (Capture) -> Unit,
    onBack: () -> Unit,
    onOverview: () -> Unit,
    onSphere: (uri: String) -> Unit,
    onTrash: (Capture) -> Unit,
    trash: TrashActions?,
    onEditVideo: (Capture) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Not saved: behind the editor new files move the numbers, [first] is what was last seen.
    val count by rememberUpdatedState(captures.size)
    val pager = remember { PagerState(currentPage = captures.indexOf(first).coerceAtLeast(0)) { count } }
    val capture = captures[pager.currentPage.coerceIn(captures.indices)]
    val settled = captures.getOrNull(pager.settledPage)
    val video = remember { VideoState(context) }
    DisposableEffect(video) { onDispose(video::release) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { video.pause() }

    var controls by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var hdr by remember { mutableStateOf(false) }
    // Every touch of the controls keeps them a while longer over a playing video.
    var touches by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf<Pair<Capture, SlowMotion>?>(null) }
    var savedUri by remember { mutableStateOf<String?>(null) }
    val saveError = stringResource(R.string.gallery_save_failed)
    saving?.let { (source, range) ->
        SavingCopy(source, range, onCancel = { saving = null }) { uri ->
            saving = null
            if (uri != null) savedUri = uri else scope.launch { snackbar.showSnackbar(saveError) }
        }
    }
    LaunchedEffect(savedUri, captures) {
        val uri = savedUri ?: return@LaunchedEffect
        val index = captures.indexOfFirst { it.uri == uri }
        if (index >= 0) {
            pager.scrollToPage(index)
            savedUri = null
        }
    }
    LaunchedEffect(settled?.uri, settled?.durationMs) {
        zoomed = false
        hdr = false
        settled?.let(onSeen)
        video.pause()
        val range = if (trash == null) settled?.readSlowMotion(context) else null
        video.show(settled?.takeIf { !it.photo }?.uri, range)
    }
    LaunchedEffect(goTo, captures) {
        val page = captures.indexOfFirst { it.uri == goTo }
        if (page < 0) return@LaunchedEffect
        pager.animateScrollToPage(page)
        onThere()
    }
    LaunchedEffect(video.playing, controls, touches) {
        // With TalkBack they stay, nothing could bring them back unseen.
        if (!video.playing || !controls || context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return@LaunchedEffect
        delay(CONTROLS_MS)
        controls = false
    }
    TurnsWithThePhone()
    SystemBars(visible = controls)
    HdrWindow(hdr)

    val noApp = stringResource(R.string.gallery_no_app)
    fun say(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    fun hand(opened: Boolean) {
        if (!opened) say(noApp)
    }
    var sharing by remember { mutableStateOf(emptyList<Capture>()) }
    if (sharing.isNotEmpty()) Sharing(sharing) { error ->
        sharing = emptyList()
        error?.let(::say)
    }

    var down by remember { mutableFloatStateOf(0f) }
    val leaveAt = with(LocalDensity.current) { LEAVE_DISTANCE.toPx() }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pager,
            key = { captures[it].uri },
            userScrollEnabled = !zoomed,
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    rememberDraggableState { down = (down + it).coerceAtLeast(0f) },
                    Orientation.Vertical,
                    enabled = !zoomed,
                    onDragStopped = { if (down > leaveAt) onBack() else animate(down, 0f) { value, _ -> down = value } },
                )
                .graphicsLayer {
                    translationY = down
                    alpha = 1f - (down / size.height).coerceIn(0f, 1f)
                },
        ) { page ->
            val shown = captures[page]
            val description = shown.description()
            val toggleLabel = stringResource(R.string.gallery_controls)
            Box(
                Modifier.fillMaxSize().semantics {
                    contentDescription = description
                    onClick(toggleLabel) {
                        controls = !controls
                        true
                    }
                },
            ) {
                if (shown.photo) {
                    PhotoPage(shown, tiles, settled = shown.uri == settled?.uri, { controls = !controls }, { zoomed = it }, { hdr = it })
                } else {
                    VideoPage(shown, tiles, video) { controls = !controls }
                }
                // On its picture, so it goes along with it.
                val mine = video.uri == shown.uri
                Presence(if (controls && !zoomed) Presence.SHOWN else Presence.GONE, Modifier.align(Alignment.Center)) {
                    when {
                        !shown.photo && !(mine && video.failed) -> MiddleButton(
                            if (mine && video.playing) R.drawable.ic_gallery_pause else R.drawable.ic_gallery_play,
                            if (mine && video.playing) R.string.gallery_pause else R.string.gallery_play,
                        ) {
                            touches++
                            if (mine) video.toggle()
                        }
                        trash != null -> Unit
                        shown.sphere -> MiddleButton(R.drawable.ic_gallery_sphere, R.string.gallery_view_sphere) { onSphere(shown.uri) }
                        shown.panorama -> MiddleButton(R.drawable.ic_gallery_panorama, R.string.gallery_view_panorama) { onSphere(shown.uri) }
                    }
                }
            }
        }

        val range = video.slowMotion?.takeIf { video.uri == capture.uri && !video.failed && trash == null }
        val showOriginal = range != null
        val presence = if (controls) Presence.SHOWN else Presence.GONE
        Presence(presence, Modifier.align(Alignment.TopCenter)) {
            TopControls(
                capture, onBack,
                onOpenWith = { hand(openWith(context, capture)) }.takeIf { trash == null },
                // A photo's "Edit" goes to another app anyway.
                onEditWith = { hand(edit(context, capture)) }.takeIf { !capture.photo },
                onSave = range?.let { selected ->
                    {
                        video.pause()
                        saving = capture to selected
                    }
                },
                onShareOriginal = { hand(share(context, listOf(capture))) }.takeIf { range?.edited == true },
            )
        }
        Presence(presence, Modifier.align(Alignment.BottomCenter)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(if (range != null) RANGE_SCRIM else Brush.verticalGradient(listOf(Color.Transparent, SCRIM)))
                    .windowInsetsPadding(viewerInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(top = 24.dp, bottom = 8.dp),
            ) {
                if (!capture.photo) {
                    if (range != null) {
                        SlowMotionRow(range, onChange = { next, position ->
                            video.preview(position)
                            video.setRange(next)
                        }, onFinish = {
                            video.endPreview()
                            if (video.uri == capture.uri) video.slowMotion?.let { capture.rememberRange(context, it) }
                        })
                    }
                    SeekRow(if (video.uri == capture.uri) video.positionMs else 0, capture.durationMs, range) {
                        touches++
                        video.seek(it)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    if (trash != null) {
                        trash.Buttons { listOf(capture) }
                        return@Row
                    }
                    Action(R.drawable.ic_gallery_overview, stringResource(R.string.gallery_overview)) { onOverview() }
                    val editLabel = stringResource(if (showOriginal) R.string.gallery_edit_original else R.string.gallery_edit)
                    Action(R.drawable.ic_gallery_share, stringResource(R.string.gallery_share)) {
                        video.pause()
                        sharing = listOf(capture)
                    }
                    Action(R.drawable.ic_gallery_edit, editLabel) {
                        if (capture.photo) hand(edit(context, capture)) else onEditVideo(capture)
                    }
                    // A clip in a Filmchen's folder is the Filmchen's to delete.
                    if (capture.filmchen == null) Action(R.drawable.ic_gallery_delete, stringResource(R.string.gallery_delete)) { onTrash(capture) }
                }
            }
        }
    }
}

@Composable
private fun TopControls(
    capture: Capture,
    onBack: () -> Unit,
    onOpenWith: (() -> Unit)?,
    onEditWith: (() -> Unit)?,
    onSave: (() -> Unit)?,
    onShareOriginal: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val kind = when {
        capture.slowMotion -> stringResource(R.string.gallery_slow_motion)
        capture.timeLapse -> stringResource(R.string.gallery_time_lapse)
        else -> null
    }
    val rate by key(capture.uri) { produceState<String?>(null) { if (kind != null) value = capture.captureRateText(capture.readCaptureRate(context)) } }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to SCRIM, 0.6f to SCRIM.copy(alpha = 0.5f), 1f to Color.Transparent))
            .windowInsetsPadding(viewerInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_gallery_back), stringResource(R.string.gallery_back), tint = CameraChromeColors.primaryGlyph)
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(dayText(capture.day()), style = MaterialTheme.typography.titleMedium, color = CameraChromeColors.primaryGlyph)
            Text(
                listOfNotNull(timeText(capture), kind?.let { listOfNotNull(it, rate).joinToString(" ") }).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = CameraChromeColors.primaryGlyph,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onOpenWith != null) Box {
            IconButton(onClick = { menu = true }) {
                Icon(painterResource(R.drawable.ic_gallery_more), stringResource(R.string.gallery_more), tint = CameraChromeColors.primaryGlyph)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (onSave != null) DropdownMenuItem(
                    text = { Text(stringResource(R.string.gallery_save_copy)) },
                    modifier = Modifier.testTag(GalleryTool.SLO_COPY.name),
                    onClick = {
                        menu = false
                        onSave()
                    },
                )
                if (onShareOriginal != null) DropdownMenuItem(
                    text = { Text(stringResource(R.string.gallery_share_original)) },
                    modifier = Modifier.testTag(GalleryTool.SLO_SHARE_ORIGINAL.name),
                    onClick = {
                        menu = false
                        onShareOriginal()
                    },
                )
                DropdownMenuItem(text = {
                    Text(stringResource(if (onSave != null) R.string.gallery_open_original else R.string.gallery_open_with))
                }, onClick = {
                    menu = false
                    onOpenWith()
                })
                if (onEditWith != null) DropdownMenuItem(text = { Text(stringResource(R.string.gallery_edit_with)) }, onClick = {
                    menu = false
                    onEditWith()
                })
            }
        }
    }
}

@Composable
internal fun Action(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else CameraUiMetrics.DisabledAlpha)
            .widthIn(min = 80.dp, max = 128.dp)
            .heightIn(min = 56.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = CameraChromeColors.primaryGlyph)
        Text(label, style = MaterialTheme.typography.labelMedium, color = CameraChromeColors.primaryGlyph, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SeekRow(positionMs: Long, durationMs: Long, range: SlowMotion?, onSeek: (Long) -> Unit) {
    // At high playback speed the player's clock can briefly run ahead of the final sample.
    val position = positionMs.coerceIn(0, durationMs)
    val side = if (range != null) Modifier.widthIn(min = SLOW_LABEL_WIDTH) else Modifier
    val label = stringResource(R.string.gallery_position)
    // The slider follows the file like the handles above it, the clock what the viewer sees.
    fun clock(ms: Long) = durationText(range?.playedMs(ms) ?: ms)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(position), modifier = side, style = MaterialTheme.typography.labelMedium, color = CameraChromeColors.primaryGlyph)
        Slider(
            value = position.toFloat(),
            onValueChange = { onSeek(it.toLong()) },
            valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
            // The default dark gray would vanish in the darker scrim.
            colors = if (range != null) SliderDefaults.colors(inactiveTrackColor = CameraChromeColors.primaryGlyph.copy(alpha = 0.3f)) else SliderDefaults.colors(),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = label },
        )
        Text(clock(durationMs), modifier = side, textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium, color = CameraChromeColors.primaryGlyph)
    }
}

/** The one thing to do with a capture, in its middle. */
@Composable
private fun MiddleButton(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit) {
    Box(
        Modifier.size(64.dp).clip(CircleShape).background(CameraChromeColors.overlayContainer).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), stringResource(label), tint = CameraChromeColors.primaryGlyph, modifier = Modifier.size(32.dp))
    }
}

/** In place of a photo or video that cannot be read. */
@Composable
internal fun Unreadable() {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.gallery_unreadable),
            style = MaterialTheme.typography.bodyLarge,
            color = CameraChromeColors.primaryGlyph,
            textAlign = TextAlign.Center,
        )
    }
}

/** The app is fixed to portrait; a landscape video would be a narrow strip there. Follows the system's rotation lock. */
@Composable
private fun TurnsWithThePhone() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        onDispose { activity.requestedOrientation = before }
    }
}

/** The system's bars come and go with the controls; back when the viewer leaves. */
@Composable
private fun SystemBars(visible: Boolean) {
    val bars = LocalActivity.current?.window?.insetsController ?: return
    LaunchedEffect(bars, visible) {
        bars.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) bars.show(SystemInsets.Type.systemBars()) else bars.hide(SystemInsets.Type.systemBars())
    }
    DisposableEffect(bars) { onDispose { bars.show(SystemInsets.Type.systemBars()) } }
}

/** Ultra HDR photos only shine in a window that asks for it. */
@Composable
private fun HdrWindow(hdr: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, hdr) {
        if (hdr) window.colorMode = ActivityInfo.COLOR_MODE_HDR
        onDispose { if (hdr) window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT }
    }
}

/** Whether the bars show or not, so the controls never jump. */
internal val viewerInsets: WindowInsets
    @OptIn(ExperimentalLayoutApi::class)
    @Composable get() = WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.navigationBarsIgnoringVisibility).union(WindowInsets.displayCutout)

private val SCRIM = Color.Black.copy(alpha = 0.75f)

/** Dark enough behind the upper of two rows, where the plain gradient is still nearly clear. */
private val RANGE_SCRIM = Brush.verticalGradient(0f to Color.Transparent, 0.15f to SCRIM.copy(alpha = 0.6f), 1f to SCRIM)
private val LEAVE_DISTANCE = 110.dp
private const val CONTROLS_MS = 3_000L
