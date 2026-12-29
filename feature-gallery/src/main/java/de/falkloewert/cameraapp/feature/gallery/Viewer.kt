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
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.components.Locked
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
    onBottomBarHeight: (Dp) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = captures.indexOf(first).coerceAtLeast(0)) { captures.size }
    val capture = captures[pager.currentPage.coerceIn(captures.indices)]
    val settled = captures.getOrNull(pager.settledPage)
    val video = remember { VideoState(context) }
    val stripCache = remember { FilmstripCache(context) }
    DisposableEffect(video) { onDispose(video::release) }
    DisposableEffect(stripCache) { onDispose(stripCache::close) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { video.pause() }

    var controls by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var hdr by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var stripOpen by remember { mutableStateOf(false) }
    var preciseTime by remember { mutableStateOf(false) }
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
        dragging = false
        stripOpen = false
        preciseTime = false
        settled?.let(onSeen)
        video.pause()
        val range = if (trash == null) settled?.readSlowMotion(context) else null
        video.show(settled?.takeIf { !it.photo }?.uri, range)
    }
    LaunchedEffect(video.uri, video.durationMs) {
        val activeUri = video.uri ?: return@LaunchedEffect
        val activeCapture = captures.firstOrNull { it.uri == activeUri }
        video.loadFrames(activeUri, activeCapture?.durationMs ?: 0L)
    }
    LaunchedEffect(video.playing) {
        if (video.playing) preciseTime = false
    }
    LaunchedEffect(goTo, captures) {
        val page = captures.indexOfFirst { it.uri == goTo }
        if (page < 0) return@LaunchedEffect
        pager.animateScrollToPage(page)
        onThere()
    }
    LaunchedEffect(video.playing, controls, touches, video.scrubbing) {
        // With TalkBack they stay, nothing could bring them back unseen.
        if (!video.playing || !controls || video.scrubbing || context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return@LaunchedEffect
        delay(CONTROLS_MS)
        controls = false
    }
    TurnsWithThePhone()
    SystemBars(visible = controls)
    HdrWindow(hdr)

    val noApp = stringResource(R.string.gallery_no_app)
    fun hand(opened: Boolean) {
        if (!opened) scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(noApp)
        }
    }

    var down by remember { mutableFloatStateOf(0f) }
    val leaveAt = with(density) { LEAVE_DISTANCE.toPx() }
    val gestureLocked = zoomed || video.scrubbing
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pager,
            key = { captures[it].uri },
            userScrollEnabled = !gestureLocked,
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .draggable(
                    rememberDraggableState { down = (down + it).coerceAtLeast(0f) },
                    Orientation.Vertical,
                    enabled = !gestureLocked,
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
                        if (!video.scrubbing) controls = !controls
                        true
                    }
                },
            ) {
                if (shown.photo) {
                    PhotoPage(shown, tiles, settled = shown.uri == settled?.uri, { if (!video.scrubbing) controls = !controls }, { zoomed = it }, { hdr = it })
                } else {
                    VideoPage(shown, tiles, video) { if (!video.scrubbing) controls = !controls }
                }
                // On its picture, so it goes along with it.
                val mine = video.uri == shown.uri
                Presence(if (controls && !zoomed && !dragging) Presence.SHOWN else Presence.GONE, Modifier.align(Alignment.Center)) {
                    when {
                        !shown.photo && !(mine && video.failed) -> MiddleButton(
                            if (mine && video.playWanted) R.drawable.ic_gallery_pause else R.drawable.ic_gallery_play,
                            if (mine && video.playWanted) R.string.gallery_pause else R.string.gallery_play,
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
                onSave = range?.let { selected ->
                    {
                        video.pause()
                        saving = capture to selected
                    }
                },
            )
        }
        Presence(presence, Modifier.align(Alignment.BottomCenter)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to SCRIM.copy(alpha = 0.55f), 1f to SCRIM))
                    .windowInsetsPadding(viewerInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { with(density) { onBottomBarHeight(it.height.toDp()) } }
                        .padding(top = 16.dp, bottom = 8.dp),
                ) {
                    if (!capture.photo) {
                        if (range != null) {
                            // Hide while the floating filmstrip occupies this band; lock while scrubbing on the slider.
                            Presence(if (stripOpen) Presence.GONE else Presence.SHOWN) {
                                Locked(video.scrubbing) {
                                    SlowMotionRow(range, onChange = { next, position ->
                                        touches++
                                        video.pause()
                                        video.setRange(next)
                                        video.seek(position)
                                    }, onFinish = {
                                        if (video.uri == capture.uri) video.slowMotion?.let { capture.rememberRange(context, it) }
                                    })
                                }
                            }
                        }
                        key(capture.uri) {
                            val mine = video.uri == capture.uri
                            val effectiveDuration = if (mine) video.effectiveDurationMs(capture.durationMs) else capture.durationMs
                            val active = mine && !video.failed && effectiveDuration > 0L
                            // At high playback speed the player's clock can briefly run ahead of the final sample.
                            val position = if (mine) video.positionMs.coerceIn(0L, effectiveDuration.coerceAtLeast(0L)) else 0L
                            val index = if (active) video.frameIndex(capture.durationMs) else null
                            VideoControls(
                                uri = capture.uri,
                                positionMs = position,
                                durationMs = effectiveDuration,
                                enabled = active,
                                alignWithRange = range != null,
                                preciseTime = preciseTime && mine,
                                canStepBack = index?.canStep(position, -1, video.afterPlayback) == true,
                                canStepForward = index?.canStep(position, 1, video.afterPlayback) == true,
                                stripCache = stripCache,
                                onScrubStart = {
                                    touches++
                                    preciseTime = true
                                    video.scrubStart(capture.uri)
                                },
                                onScrubTo = { video.scrubTo(capture.uri, it) },
                                onScrubEnd = {
                                    touches++
                                    video.scrubEnd(capture.uri, capture.durationMs)
                                },
                                onDragChange = { dragging = it },
                                onStripOpenChange = { stripOpen = it },
                                onTalkBackSeek = {
                                    touches++
                                    preciseTime = true
                                    video.seekDirect(capture.uri, it)
                                },
                                onStepBack = {
                                    touches++
                                    if (video.stepFrame(capture.uri, -1, capture.durationMs)) preciseTime = true
                                },
                                onStepForward = {
                                    touches++
                                    if (video.stepFrame(capture.uri, 1, capture.durationMs)) preciseTime = true
                                },
                                onStepHoldStart = {
                                    touches++
                                    video.scrubStart(capture.uri)
                                },
                                onStepHoldEnd = {
                                    touches++
                                    video.scrubEnd(capture.uri, capture.durationMs)
                                },
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        if (trash != null) {
                            trash.Buttons { listOf(capture) }
                            return@Row
                        }
                        Action(R.drawable.ic_gallery_overview, stringResource(R.string.gallery_overview)) { onOverview() }
                        val shareLabel = stringResource(if (showOriginal) R.string.gallery_share_original else R.string.gallery_share)
                        val editLabel = stringResource(if (showOriginal) R.string.gallery_edit_original else R.string.gallery_edit)
                        Action(R.drawable.ic_gallery_share, shareLabel) { hand(share(context, listOf(capture))) }
                        Action(R.drawable.ic_gallery_edit, editLabel) { hand(edit(context, capture)) }
                        // A clip in a Filmchen's folder is the Filmchen's to delete.
                        if (capture.filmchen == null) Action(R.drawable.ic_gallery_delete, stringResource(R.string.gallery_delete)) { onTrash(capture) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopControls(capture: Capture, onBack: () -> Unit, onOpenWith: (() -> Unit)?, onSave: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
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
                timeText(capture),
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
                DropdownMenuItem(text = {
                    Text(stringResource(if (onSave != null) R.string.gallery_open_original else R.string.gallery_open_with))
                }, onClick = {
                    menu = false
                    onOpenWith()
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
private val LEAVE_DISTANCE = 110.dp
private const val CONTROLS_MS = 3_000L
