package de.falkloewert.cameraapp.v2

import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.TrailKind
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
import de.falkloewert.cameraapp.core.ui.components.TopSlideBar
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.filmchen.FilmchenSheet
import de.falkloewert.cameraapp.feature.filmchen.recordingName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The controls fade to this while the dual bubble moves, so its landing spot behind them shows. */
private const val MOVING_BUBBLE_CONTROLS_ALPHA = 0.3f

/** A tap that started focusing, at [offset] in viewfinder pixels. Identity, not value, tells taps apart. */
private class FocusTap(val offset: Offset, val showSliders: Boolean)

/** Width of the viewfinder of [aspect] (width to height) that fits [maxWidth] by [maxHeight]. */
private fun viewfinderWidth(maxWidth: Dp, maxHeight: Dp, aspect: Float): Dp = minOf(maxWidth, maxHeight * aspect)

/** Container color of controls floating over the live viewfinder. */
internal fun overlayContainer(): Color = CameraChromeColors.overlayContainer

/**
 * The camera screen: viewfinder in the shape of the saved frame, top-aligned like Google Camera (3:4 photo,
 * 9:16 video) with pinch to zoom, tap to focus and double tap to switch the lens, the controls on a scrim
 * at the bottom, recording timer and snackbar on top, and a notice card when the camera is dead.
 */
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    state: CameraScreenState,
    onMicHintClick: () -> Unit,
    updateAvailable: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // The viewfinder box has the aspect of the capture (4:3 photo, 16:9 video, both portrait) and the engine
    // binds the preview with the same ratio, so FIT shows the saved frame without cropping. Slow motion
    // takes no resolution selector and may deliver another ratio, FIT then letterboxes instead of cropping.
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            keepScreenOn = true
        }
    }
    val scope = rememberCoroutineScope()
    // A rebind (mode, lens, dual) turns the preview black until the new session streams; its last frame stays
    // meanwhile (Falk 2026-12-01: "irritierend").
    val frozen = remember(previewView, scope) { FrozenFrame(previewView, scope) }
    var lastShownAspect by remember { mutableFloatStateOf(state.viewfinderAspect) }
    val shownViewfinderAspect = state.displayAspect(lastShownAspect, frozen.protectSurface, frozen.image != null)
    // Commit only an applied layout. The overlay and the resize must appear in the same frame.
    if (shownViewfinderAspect != lastShownAspect) SideEffect { lastShownAspect = shownViewfinderAspect }
    val blackProbe = remember(previewView) { BlackFrameProbe(previewView) }
    val frozenAlpha = remember { Animatable(1f) }
    val bind = {
        viewModel.bind(previewView.surfaceProvider, lifecycleOwner, previewView::snapshot, frozen::streaming, frozen::preparePreview) {
            frozen.freeze()
        }
    }
    DisposableEffect(previewView, lifecycleOwner) {
        bind()
        onDispose { viewModel.unbind() }
    }
    DisposableEffect(frozen) {
        previewView.previewStreamState.observeForever(frozen.observer)
        onDispose { previewView.previewStreamState.removeObserver(frozen.observer) }
    }
    val notice by rememberUpdatedState(state.notice)
    val binding by rememberUpdatedState(state.isBinding)
    LaunchedEffect(frozen.rebinds) {
        val cycle = frozen.rebinds
        if (cycle == 0) return@LaunchedEffect
        // A rebind during a rebind or fade shows the held frame whole again; alpha must never stay at 0 from a
        // past fade while the new frame is still being copied (Falk 2026-12-19, #238).
        frozenAlpha.snapTo(1f)
        val frozenAt = SystemClock.elapsedRealtime()
        val streamed = withTimeoutOrNull(FROZEN_FRAME_MAX_MS) {
            snapshotFlow { frozen.streamed == cycle || notice != null }.first { it }
            frozen.streamed == cycle
        } ?: false
        if (!streamed || frozen.image == null) {
            frozen.clear(cycle)
            return@LaunchedEffect
        }
        val streamMs = SystemClock.elapsedRealtime() - frozenAt
        // Every session (also dual, night, slow motion and time lapse) may report STREAMING while its surface is
        // still black for a moment (dual bubble up to 300 ms on the Pixel 9 Pro after a swap): wait bounded for a
        // picture before fading, so the frozen frame never hands over to a black frame.
        var useFastProbe = true
        var blackSince = 0L
        withTimeoutOrNull(BLACK_FRAME_MAX_MS) {
            while (true) {
                val black = if (useFastProbe) {
                    when (blackProbe.checkFast()) {
                        BlackCheck.BLACK -> {
                            val now = SystemClock.elapsedRealtime()
                            if (blackSince == 0L) blackSince = now
                            now - blackSince < DARK_SCENE_MS
                        }
                        BlackCheck.NO_PICTURE -> true
                        BlackCheck.NOT_BLACK -> false
                        BlackCheck.UNAVAILABLE -> {
                            useFastProbe = false
                            previewView.showsBlackFallback()
                        }
                    }
                } else {
                    previewView.showsBlackFallback()
                }
                if (!black) break
                delay(if (useFastProbe) BLACK_FRAME_POLL_MS else BLACK_FRAME_FALLBACK_POLL_MS)
            }
        }
        // Dual streams a moment before it counts as bound. Until then the lens cue stands, and it goes before the picture comes.
        withTimeoutOrNull(BLACK_FRAME_MAX_MS) { snapshotFlow { binding && notice == null }.first { !it } }
        // Allow one extra frame for the less precise fallback before starting the fade.
        repeat(if (useFastProbe) 1 else 2) { withFrameNanos { } }
        // What the user waits for (#302): the engine's "State BINDING" line is the tap, this one the new picture.
        Log.d("CameraScreen", "Switch picture ${SystemClock.elapsedRealtime() - frozenAt} ms after the frozen frame (stream=$streamMs)")
        frozenAlpha.animateTo(0f, tween(FROZEN_FRAME_FADE_MS))
        frozen.clear(cycle)
        // Reset while image is null so a subsequent switch never renders 1 frame at alpha = 0f.
        frozenAlpha.snapTo(1f)
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val messageText = state.message?.let { stringResource(it.kind.textRes()) }
    LaunchedEffect(state.message?.id) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(checkNotNull(messageText))
        viewModel.onMessageShown(message.id)
    }

    ImmersiveStatusBar()
    val glyphAngle = rememberAnimatedGlyphRotation(state.glyphRotation)
    val switchTurn = rememberSwitchTurn(state.lens)
    val chrome = CameraChromeColors
    // Height of the black band over the viewfinder, the status bar's space (see cameraTopInsets).
    val density = LocalDensity.current
    val band = with(density) { cameraTopInsets.getTop(density).toDp() }
    val flashAlpha = rememberShutterFeedback(state.cue, viewModel::onCueHandled)
    val currentState by rememberUpdatedState(state)
    // Until the new session streams, just before its picture fades in. A single camera is BOUND before its first picture.
    val lensCue = rememberLensCue(state.lens) {
        currentState.notice == null && (currentState.isBinding || frozen.streamed != frozen.rebinds)
    }
    // The dark tone belongs to the frozen frame and fades with it. Not while recording.
    var frozenDim by remember { mutableStateOf(false) }
    if (lensCue != null) frozenDim = !state.isRecording else if (frozen.image == null) frozenDim = false
    val tipPicker = remember { AstroTipPicker() }
    LaunchedEffect(state.astroCapture == null) { if (state.astroCapture == null) tipPicker.reset() }
    // Last tap that focused; a plain class, so every tap is a new key even at the same spot.
    var focusTap by remember { mutableStateOf<FocusTap?>(null) }
    // A rebind (mode or lens change) cancels the focus, so the ring goes too; brightness and warmth stay (#112).
    LaunchedEffect(state.mode, state.lens) { focusTap = null }
    LaunchedEffect(state.canFocus) { if (!state.canFocus) focusTap = null }
    // A gallery can delete the last capture while the camera screen stays composed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ThumbnailCache.clear() }
    // The camera stays bound in the background, so the self-timer would shoot on return.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.cancelCountdown()
        viewModel.cancelAstroFlow()
    }
    AstroMotionSource(
        active = state.screenMode == ScreenMode.ASTRO || state.astroRunning,
        onMotion = viewModel::onAstroMotion,
    )
    AstroCountdownTone(state.astroCountdown)
    BackHandler(enabled = state.longExposure && state.astroCapture != null) {
        if (state.stackScreenSaver) viewModel.wakeLongExposure() else viewModel.onShutter()
    }
    var settingsOpen by remember { mutableStateOf(false) }
    var filmchenSheetOpen by remember { mutableStateOf(false) }
    val filmchen = viewModel.filmchen?.state?.collectAsStateWithLifecycle()?.value
    // Where a saved capture flies to (CaptureFlight), in root coordinates; null while not on screen.
    var thumbnailBounds by remember { mutableStateOf<Rect?>(null) }
    var filmchenBounds by remember { mutableStateOf<Rect?>(null) }
    // The rail's timer capsule (#136): a tap in the viewfinder closes it instead of focusing.
    var timerPicking by rememberSaveable { mutableStateOf(false) }
    val footer = with(density) {
        CameraFooter(WindowInsets.navigationBars.getBottom(density).toDp(), MaterialTheme.typography.labelSmall.lineHeight.toDp())
    }
    // The tile the sheet opens on (#218): the sliders tile from the Regler button, the night tile from the night pill.
    var panelInitial by remember { mutableStateOf(Control.PRO_BRIGHTNESS) }
    val sheet = rememberProSheetMotion(footer.panelHeight)
    val session = remember(sheet, sheet.visible) {
        if (sheet.visible) ProPanelState(panelInitial) else null
    }
    // Stays open through a rebind (bright/dark switch keeps it, #218); closes on busy states or modes without it.
    val panel = session?.takeIf { state.proSheetAllowed && (sheet.dragging || sheet.position.targetValue) }
    val proOpen by rememberUpdatedState(panel != null)
    LaunchedEffect(sheet, state.proSheetAllowed) {
        if (!state.proSheetAllowed && sheet.visible) sheet.moveTo(false)
    }
    LaunchedEffect(sheet.visible) {
        // Next opening without an explicit tile starts from the dock's Regler button (also the drag gesture).
        if (!sheet.visible) panelInitial = Control.PRO_BRIGHTNESS
    }
    val openPanel: (Control) -> Unit = { tile ->
        panelInitial = tile
        sheet.moveTo(true)
    }
    LaunchedEffect(panel) {
        if (panel != null) {
            timerPicking = false
            focusTap = null
        }
    }
    var hasInfo by remember { mutableStateOf(false) }
    val infoProgress = animateFloatAsState(
        targetValue = if (panel != null && hasInfo) 1f else 0f,
        animationSpec = tween(FADE_MS, easing = SLIDE_EASING),
        label = "proInfo",
    )
    val infoBarHeight = with(density) { MaterialTheme.typography.labelSmall.lineHeight.toDp() } + CameraSpacing.Sm * 2
    BackHandler(enabled = sheet.visible) {
        if (timerPicking) timerPicking = false else sheet.moveTo(false)
    }
    // The bubble's bottom corners lie behind the controls, which fade while it moves to show where it lands.
    // A pinch on the viewfinder is running: the zoom pill shows its wheel (#269).
    var pinching by remember { mutableStateOf(false) }
    var bubbleMoving by remember { mutableStateOf(false) }
    // A tapped bubble shows its handle and arrows; a tap on the viewfinder then only lets go of it (Falk 2026-12-07:
    // no focus jump that a recording would keep).
    val bubbleSelection = rememberBubbleSelection()
    LaunchedEffect(state.bubbleCorner == null) { if (state.bubbleCorner == null) bubbleSelection.select(false) }
    val controlsAlpha = animateFloatAsState(if (bubbleMoving) MOVING_BUBBLE_CONTROLS_ALPHA else 1f, label = "controlsAlpha")

    if (state.ringLight) FullBrightness()
    // Test tags (the ControlMap names) become resource ids for the acceptance UI walk (scripts/acceptance/). With the
    // ring light on, the bars around the viewfinder shine white; the picture itself stays whole (Falk 2026-12-11).
    val background = if (state.ringLight) Color.White else chrome.cameraChromeBackground
    Box(
        Modifier.fillMaxSize().background(background)
            .semantics { testTagsAsResourceId = true }
            .observeProReset(panel),
    ) {
        // Behind the preview and controls: only taps on unused chrome reach this layer.
        panel?.let {
            Box(Modifier.fillMaxSize().pointerInput(sheet) { detectTapGestures { sheet.moveTo(false) } })
        }
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(cameraTopInsets)) {
            val aspect = viewfinderAspectForWindow(shownViewfinderAspect, maxWidth > maxHeight)
            val width = viewfinderWidth(maxWidth, (maxHeight - footer.dockHeight).coerceAtLeast(0.dp), aspect)
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .size(width, width / aspect),
            ) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                frozen.image?.let {
                    Image(
                        it,
                        contentDescription = null,
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = frozenAlpha.value },
                        contentScale = ContentScale.Crop,
                        colorFilter = if (frozenDim) ColorFilter.tint(LENS_CUE_DIM, BlendMode.SrcAtop) else null,
                    )
                }
                if (state.showGrid) ThirdsGrid()
                // Below the gestures and the bubble. Not behind an open sheet, where it would still buzz.
                ViewfinderLevel(
                    active = state.showLevel && state.notice == null && !bubbleMoving && !settingsOpen && !filmchenSheetOpen,
                    front = state.lens == LensFacing.FRONT,
                    // As long as the ring and its sliders, a move of a slider keeps both.
                    focusing = focusTap != null,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        // Tap first, pinch second: the later modifier sees the events first and consumes
                        // the moves of a pinch, which cancels the tap detector in front of it. In the
                        // other order the lifted finger of a pinch would count as a tap.
                        .pointerInput(Unit) {
                            // The tap comes after the double tap's window: what counts is whether the bubble was
                            // selected when the finger came down, so a timeout in between does not let it focus.
                            var dismisses = false
                            var closesTimer = false
                            detectTapGestures(
                                onPress = {
                                    dismisses = bubbleSelection.selected
                                    closesTimer = timerPicking
                                },
                                onTap = { offset ->
                                    if (closesTimer) {
                                        timerPicking = false
                                    } else if (dismisses) {
                                        bubbleSelection.select(false)
                                    } else if (currentState.canFocus) {
                                        focusTap = FocusTap(offset, showSliders = !proOpen)
                                        viewModel.focusAt(
                                            previewView.meteringPointFactory.createPoint(offset.x, offset.y),
                                            offset.x / size.width,
                                            offset.y / size.height,
                                        )
                                    }
                                },
                                onDoubleTap = {
                                    bubbleSelection.select(false)
                                    viewModel.onViewfinderDoubleTap()
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, _, zoom, _ ->
                                if (zoom != 1f) {
                                    pinching = true
                                    viewModel.pinchZoom(zoom)
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            // The detector above does not tell when it ends: a pinch lasts as long as two fingers are down.
                            val endPinch = {
                                pinching = false
                                viewModel.endPinch()
                            }
                            try {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.changes.count { it.pressed } < 2) endPinch()
                                    }
                                }
                            } finally {
                                endPinch()
                            }
                        },
                )
                // Above the viewfinder gestures: a tap on the bubble does not focus the camera in the frame.
                state.bubbleCorner?.let { corner ->
                    DualBubble(
                        corner = corner,
                        size = state.bubbleSize,
                        style = state.bubbleStyle,
                        looks = state.bubbleLooks,
                        borderColor = state.bubbleBorderColor,
                        selection = bubbleSelection,
                        recording = state.isRecording,
                        viewfinderWidth = width,
                        viewfinderAspect = aspect,
                        onDrag = viewModel::dragBubble,
                        onMove = viewModel::moveBubble,
                        onResize = viewModel::resizeBubble,
                        onStyle = viewModel::styleBubble,
                        onDoubleTap = viewModel::onViewfinderDoubleTap,
                        onMoving = { bubbleMoving = it },
                    )
                }
                // Top left, below a bubble that sits there (it would cover the badge).
                // The trail chips fill the header's width, so the badge moves one row down in that mode.
                val badgeTop = badgeTopOffsetDp(state.bubbleCorner, state.bubbleSize, aspect, (width / aspect).value) +
                    if (state.longExposure) CameraSpacing.MinTouchTarget.value else 0f
                FadeAway(
                    state.adjustmentBadge.takeIf { panel == null },
                    Modifier.align(Alignment.TopStart).padding(start = CameraSpacing.Sm, top = badgeTop.dp).graphicsLayer { alpha = controlsAlpha.value },
                ) { badge ->
                    Tagged(Control.ADJUSTMENTS) { AdjustmentBadgeChip(badge, onReset = viewModel::resetAdjustments) }
                }
                focusTap?.let { tap ->
                    key(tap) {
                        FocusControls(
                            band = sliderBand(state.bubbleCorner, state.warmth != null),
                            center = tap.offset,
                            exposure = state.exposure.takeIf { tap.showSliders },
                            warmth = state.warmth.takeIf { tap.showSliders },
                            onExposure = viewModel::setExposure,
                            onWarmth = viewModel::setWarmth,
                            onReset = viewModel::resetAdjustments,
                            onGone = { if (focusTap === tap) focusTap = null },
                        )
                    }
                }
                TopSlideBar(
                    progress = infoProgress,
                    modifier = Modifier.align(Alignment.TopCenter)
                        .padding(top = (railTop(band) - band - CameraSpacing.Sm).coerceAtLeast(0.dp))
                        .fillMaxWidth(),
                ) {
                    ProInfo(
                        viewModel = viewModel,
                        open = panel != null,
                        nightSession = state.nightShutter || state.screenMode == ScreenMode.ASTRO,
                        progress = infoProgress,
                        barHeight = infoBarHeight,
                        onLine = { hasInfo = it },
                    )
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = flashAlpha.value }.background(Color.Black))
                FadeAway(state.countdown, Modifier.align(Alignment.Center)) { Countdown(it, glyphAngle) }
                // Top middle, below whatever stands there. One lens only: the engine picks it at the start, nobody switched.
                val cueTop = when {
                    panel != null && hasInfo -> (railTop(band) - band).coerceAtLeast(CameraSpacing.Sm) + infoBarHeight
                    topSlot(state) != TopSlot.NONE -> CameraSpacing.Sm * 2 + CameraSpacing.MinTouchTarget
                    else -> CameraSpacing.Sm
                }
                LensCue(
                    lensCue.takeIf { state.canSwitchLens && state.notice == null },
                    glyphAngle = glyphAngle,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = cueTop),
                )
                // Night shot: target circle, gyro dot and the seconds until saved; a buzz when it is.
                FadeAway(state.holdStill.takeIf { it }, Modifier.align(Alignment.Center)) { HoldStillTarget(state.nightTimes, glyphAngle) }
                HoldStillDoneHaptic(state.holdStill, state.triggerSeq)
                // Astro (#224): progressive preview of the latest stacked frame, waiting hint, countdown and big timer.
                state.astroCapture?.preview?.let { frame ->
                    val image = remember(frame) { frame.asImageBitmap() }
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                FadeAway(state.astroWaiting.takeIf { it }, Modifier.align(Alignment.Center)) { AstroWaitingHint() }
                FadeAway(state.astroCountdown, Modifier.align(Alignment.Center)) { AstroCountdownOverlay(it, glyphAngle) }
                FadeAway(true.takeIf { state.longExposure && state.astroCapture != null && !state.stackScreenSaver },
                    Modifier.align(Alignment.Center)) { HoldStillTarget(null, glyphAngle) }
                state.astroCapture?.takeIf { !state.longExposure }?.let { capture ->
                    AstroTimerOverlay(capture.elapsedMs, capture.totalMs, Modifier.align(Alignment.Center))
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(cameraTopInsets)
                .padding(top = CameraSpacing.Sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // One slot, its contents cross-fade; the leaving one keeps the state it had (Presence.kt).
            AnimatedContent(
                targetState = state,
                contentKey = ::topSlot,
                transitionSpec = { fadeIn(tween(FADE_MS)) togetherWith fadeOut(tween(FADE_MS)) },
                contentAlignment = Alignment.Center,
                modifier = Modifier.heightIn(min = CameraSpacing.MinTouchTarget),
                label = "topSlot",
            ) { shown ->
                Locked(transition.targetState == EnterExitState.PostExit) {
                    Box(Modifier.heightIn(min = CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
                        when (topSlot(shown)) {
                            TopSlot.RECORDING ->
                                RecordingTimer(
                                    shown.recordingStartedAt,
                                    shown.recordingStoppedAt,
                                    shown.isPaused,
                                    shown.mode,
                                    shown.timeLapseFactor,
                                    filmchenName = filmchen?.let { recordingName(it) },
                                )
                            TopSlot.MIC_HINT -> Tagged(Control.MIC_HINT) { MicHint(onMicHintClick) }
                            TopSlot.SLOW_MOTION -> Tagged(Control.SLOW_MOTION_RATE) {
                                SpeedRow {
                                    shown.slowMotionRates.forEach { chip ->
                                        SpeedChip("1/${chip.factor}", chip.active, stringResource(R.string.slow_motion_rate, chip.factor)) {
                                            viewModel.setSlowMotionRate(chip.fps)
                                        }
                                    }
                                }
                            }
                            TopSlot.TIME_LAPSE -> Tagged(Control.TIME_LAPSE_FACTOR) {
                                SpeedRow {
                                    shown.timeLapseFactors.forEach { chip ->
                                        SpeedChip(chip.factor.toString(), chip.active, stringResource(R.string.time_lapse_factor, chip.factor)) {
                                            viewModel.setTimeLapseFactor(chip.factor)
                                        }
                                    }
                                }
                            }
                            TopSlot.TRAILS -> Tagged(Control.TRAIL_KIND) {
                                SpeedRow {
                                    shown.trailKinds.forEach { chip ->
                                        val label = stringResource(if (chip.kind == TrailKind.LIGHT) R.string.long_light_trails else R.string.long_star_trails)
                                        HeaderChip(label, chip.active, label) { viewModel.setTrailKind(chip.kind) }
                                    }
                                }
                            }
                            TopSlot.HOLD_STILL -> HoldStillHint()
                            TopSlot.NONE -> Unit
                        }
                    }
                }
            }
            SnackbarHost(snackbarHostState)
        }

        Rail(
            rail = state.rail,
            filmchen = filmchen?.takeIf { it.loaded && state.showFilmchen },
            glyphAngle = glyphAngle,
            onLight = viewModel::toggleLight,
            onNight = viewModel::toggleNight,
            onDual = viewModel::toggleDual,
            onOpenFilmchen = { filmchenSheetOpen = true },
            onFilmchenBounds = { filmchenBounds = it },
            onTimer = viewModel::setTimer,
            timerPicking = timerPicking,
            onTimerPicking = { timerPicking = it },
            onGrid = viewModel::setGrid,
            onPauseTimer = viewModel::setPauseTimer,
            onSwitchLens = viewModel::switchLens,
            switchTurn = switchTurn,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(
                    top = railTop(band),
                    end = CameraSpacing.Sm,
                    bottom = footer.zoomTop + CameraSpacing.Sm,
                )
                .layout { measurable, constraints ->
                    val shiftPx = (infoBarHeight * infoProgress.value).roundToPx().coerceIn(0, constraints.maxHeight)
                    // Keep the bottom fixed above the zoom pill/ruler, including when the rail scrolls.
                    val rail = measurable.measure(constraints.offset(vertical = -shiftPx))
                    layout(rail.width, rail.height + shiftPx) { rail.place(0, shiftPx) }
                }
                .graphicsLayer { alpha = controlsAlpha.value },
        )

        // The „?“ in the black band over the viewfinder, like Google Camera (#138), in the column of the rail's buttons.
        FadeAway(
            state.showHelp.takeIf { it },
            Modifier
                .align(Alignment.TopEnd)
                .offset(y = helpButtonTop(band))
                .padding(end = HELP_BUTTON_END),
        ) {
            IconButton(
                onClick = viewModel::openHelp,
                modifier = Modifier
                    .testTag(Control.HELP.name)
                    .graphicsLayer { alpha = controlsAlpha.value },
            ) {
                // A newer release (#138): the dot of M3's small badge, like an app icon's.
                BadgedBox(badge = { if (updateAvailable) Badge() }) {
                    Icon(
                        painterResource(R.drawable.ic_help),
                        contentDescription = stringResource(R.string.help),
                        tint = if (state.ringLight) Color.Black else Color.White,
                        modifier = Modifier.size(HELP_GLYPH).graphicsLayer { rotationZ = glyphAngle.value },
                    )
                }
            }
        }

        state.notice?.let { notice ->
            NoticeCard(
                notice = notice,
                onRetry = { bind() },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Controls(
            viewModel = viewModel,
            state = state,
            glyphAngle = glyphAngle,
            switchTurn = switchTurn,
            onOpenSettings = { settingsOpen = true },
            panel = panel,
            sheet = sheet,
            session = session,
            onOpenPanel = openPanel,
            onPanelHint = { message ->
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message)
                }
            },
            footer = footer,
            pinching = pinching,
            onThumbnailBounds = { thumbnailBounds = it },
            filmchenOn = state.showFilmchen && filmchen?.loaded == true && filmchen.target.enabled,
            tipPicker = tipPicker,
            modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = controlsAlpha.value },
        )
        CaptureFlight(
            media = state.lastSaved,
            // While recording the pause button holds the thumbnail's place: a photo taken then (#195) does not fly.
            galleryTarget = thumbnailBounds.takeIf { !state.isRecording },
            filmchenTarget = { filmchenBounds.takeIf { state.showFilmchen && filmchen?.loaded == true } },
            glyphAngle = glyphAngle,
        )

        // Over the controls: a bubble in a bottom corner shows its handle where the zoom chips are.
        state.bubbleCorner?.takeIf { bubbleSelection.selected && !bubbleMoving }?.let { corner ->
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(cameraTopInsets)) {
                val aspect = viewfinderAspectForWindow(shownViewfinderAspect, maxWidth > maxHeight)
                val width = viewfinderWidth(maxWidth, (maxHeight - footer.dockHeight).coerceAtLeast(0.dp), aspect)
                Box(Modifier.align(Alignment.TopCenter).size(width, width / aspect)) {
                    BubbleControls(
                        corner = corner,
                        size = state.bubbleSize,
                        style = state.bubbleStyle,
                        looks = state.bubbleLooks,
                        selection = bubbleSelection,
                        recording = state.isRecording,
                        viewfinderWidth = width,
                        viewfinderAspect = aspect,
                        onResize = viewModel::resizeBubble,
                        onStyle = viewModel::styleBubble,
                    )
                }
            }
        }

        state.astroCapture?.takeIf { state.longExposure }?.let { capture ->
            LongExposureOverlay(capture.elapsedMs, state.stackScreenSaver, viewModel::wakeLongExposure)
        }

        val settings = state.settings
        // Nothing left to set (e.g. a lens without choices): the sheet closes and stays closed.
        LaunchedEffect(settings == null) { if (settings == null) settingsOpen = false }
        if (settingsOpen && settings != null) {
            SettingsSheet(settings, viewModel, onDismiss = { settingsOpen = false })
        }
        // A recording or a mode without Filmchen closes the sheet.
        LaunchedEffect(state.showFilmchen) { if (!state.showFilmchen) filmchenSheetOpen = false }
        val controller = viewModel.filmchen
        if (filmchenSheetOpen && filmchen?.loaded == true && controller != null) {
            FilmchenSheet(
                state = filmchen,
                onChoose = controller::choose,
                onNew = controller::chooseNew,
                onOff = controller::turnOff,
                onShowAll = { viewModel.openFilmchenList() },
                onRename = controller::rename,
                // Back from the editor leads to the list.
                onOpenEditor = viewModel::openFilmchenEditor,
                onDismiss = { filmchenSheetOpen = false },
            )
        }
    }
}

/**
 * One glyph width left of the rail's column (8 dp edge + [HELP_GLYPH]): the status bar's privacy dot sits top right,
 * the „?“ must not touch it (Falk on the Pixel 9 Pro).
 */
private val HELP_GLYPH = 28.dp
private val HELP_BUTTON_END = 8.dp + HELP_GLYPH

/**
 * Top of the „?“ (48 dp) over a black band [band] high: centered on it, so where the band is lower than the button it
 * reaches above the screen edge (that part takes no taps) and a little into the viewfinder; at most a quarter above.
 */
internal fun helpButtonTop(band: Dp): Dp = maxOf((band - CameraSpacing.MinTouchTarget) / 2, -CameraSpacing.MinTouchTarget / 4)

/** Top of the rail: 8 dp under the band, lower only where the „?“ would reach it (a band under 40 dp, not the Pixel 9 Pro). */
internal fun railTop(band: Dp): Dp =
    maxOf(band + CameraSpacing.Sm, helpButtonTop(band) + CameraSpacing.MinTouchTarget + CameraSpacing.Xs)

/** [content] under the test tag of [control], see the resource ids in [CameraScreen]. */
@Composable
internal fun Tagged(control: Control, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Box(modifier.testTag(control.name)) { content() }

@StringRes
private fun MessageKind.textRes(): Int = when (this) {
    MessageKind.PHOTO_FAILED -> R.string.message_photo_failed
    MessageKind.RECORDING_FAILED -> R.string.message_recording_failed
    MessageKind.STACK_INTERRUPTED -> R.string.long_interrupted
    MessageKind.RECORDING_INTERRUPTED -> R.string.message_recording_interrupted
    MessageKind.DUAL_TIMEOUT -> R.string.message_dual_timeout
    MessageKind.NOT_READY -> R.string.message_not_ready
    MessageKind.UNSUPPORTED -> R.string.message_unsupported
    MessageKind.NO_VIEWER -> R.string.message_no_viewer
    MessageKind.GENERIC -> R.string.message_generic
    MessageKind.ASTRO_SHAKE -> R.string.astro_saved_shake
}
