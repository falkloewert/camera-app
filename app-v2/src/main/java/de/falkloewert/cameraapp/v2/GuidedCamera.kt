package de.falkloewert.cameraapp.v2

import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.ModeBarState
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.panorama.PanoramaScreen
import de.falkloewert.cameraapp.feature.panorama.SeriesExit
import de.falkloewert.cameraapp.v2.sweep.SweepCapability
import de.falkloewert.cameraapp.v2.sweep.SweepScreen
import kotlin.math.roundToInt

/** CameraScreen detaches its preview on disposal before the series opens a dedicated 4:3 session; [handover] bridges the gap. */
@Composable
internal fun GuidedCamera(
    vm: CameraViewModel,
    state: CameraScreenState,
    mode: ScreenMode,
    /** The camera is wanted again and replaces this screen in a moment. */
    leaving: Boolean,
    modeBar: ModeBarState,
    handover: ViewfinderHandover,
    updateAvailable: Boolean,
) {
    val caps by vm.capabilities.collectAsStateWithLifecycle()
    val angle = rememberAnimatedGlyphRotation(state.glyphRotation)
    val footer = with(LocalDensity.current) {
        CameraFooter(WindowInsets.navigationBars.getBottom(this).toDp(), MaterialTheme.typography.labelSmall.lineHeight.toDp())
    }
    // Leaving, [state] is already the next mode's, maybe of the other world: this screen stays whole until it is replaced.
    var modes by remember { mutableStateOf(state.worldModes) }
    if (!leaving) modes = state.worldModes
    if (mode !in modes) {
        LaunchedEffect(mode) { vm.closeGuided() }
        return
    }
    val filmchen = vm.filmchen?.state?.collectAsStateWithLifecycle()?.value
    val sphere = mode == ScreenMode.SPHERE
    val sweep = mode == ScreenMode.SWEEP
    val backOnly = sphere || sweep
    val context = LocalContext.current
    val sweepSetup = remember(sweep) { if (sweep) SweepCapability.setup(context) else null }
    val items = cameraModeItems(modes)
    // The series owns its lens (button and double tap); the arrows follow what it reports.
    val initialFacing = remember { if (backOnly) LensFacing.BACK else state.lens }
    var facing by remember { mutableStateOf(initialFacing) }
    var flipLens by remember { mutableStateOf({}) }
    val switchTurn = rememberSwitchTurn(facing)
    val sheet = rememberProSheetMotion(footer.panelHeight)
    fun choose(kind: ScreenMode) {
        // A sphere and a sweep are taken with the back camera.
        if (kind == ScreenMode.SPHERE && facing != LensFacing.BACK) flipLens()
        if (kind == ScreenMode.SWEEP && facing != LensFacing.BACK) facing = LensFacing.BACK
        vm.chooseGuided(kind)
    }
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    val cover = remember(sweep) { SeriesCover(if (sweep) null else handover.take()) }
    if (!sweep) preview?.let { handover.Offer(it, cover::held) }
    val band = with(LocalDensity.current) { cameraTopInsets.getTop(this).toDp() }
    val chrome: @Composable BoxScope.(Boolean, CameraCapability) -> Unit = { busy, lens ->
        SideEffect { facing = lens.facing }
        val shown = if (leaving) state else state.toward(mode, lens, caps.supportsDual)
        val visibility = if (busy) Presence.GONE else Presence.SHOWN
        Presence(visibility, Modifier.align(Alignment.TopEnd).padding(top = railTop(band), end = CameraSpacing.Sm, bottom = footer.zoomTop + CameraSpacing.Sm)) {
            Rail(
                rail = shown.rail, filmchen = filmchen?.takeIf { it.loaded && shown.showFilmchen }, glyphAngle = angle,
                onLight = {}, onNight = {}, onDual = {}, onFilmchen = {}, onFilmchenBounds = {},
                onTimer = {}, capsule = null, onCapsule = {}, onGrid = {}, onPauseTimer = {}, onSwitchLens = {},
            )
        }
        HelpButton(shown, updateAvailable, angle, Modifier.align(Alignment.TopEnd).offset(y = helpButtonTop(band)), onClick = {})
        // After the series' own handler, so Back closes the sheet first.
        BackHandler(enabled = sheet.visible && !busy) { sheet.moveTo(false) }
        LaunchedEffect(busy) { if (busy && sheet.visible) sheet.moveTo(false) }
        Presence(visibility, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footer.panelHeight).clipToBounds()) {
            Locked(sheet.visible) {
                Column(Modifier.fillMaxSize().graphicsLayer {
                    alpha = (sheet.position.requireOffset() / sheet.heightPx).coerceIn(0f, 1f)
                }) {
                    ModeBar(
                        items, (shown.barMode.takeIf { it in modes } ?: mode.barMode).modeBarId(), { item -> state.modeOfBarItem(item.id)?.let(vm::selectBarMode) },
                        enabled = !busy && !sheet.visible, state = modeBar,
                    )
                    Dock(shown, angle, onOpenSettings = {}, sheet, vm, onOpenPanel = {}, onOpenSeries = { sheet.moveTo(true) })
                }
            }
            if (sheet.visible) {
                Box(
                    Modifier.fillMaxSize().offset { IntOffset(0, sheet.position.requireOffset().roundToInt()) }
                        .proSheetDrag(sheet, !busy),
                ) {
                    Locked(!sheet.dragging && !sheet.position.targetValue) {
                        PanoSheet(modes.filter { it.guided }, mode, angle, ::choose) { sheet.moveTo(false) }
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        if (sweep) {
            val setup = sweepSetup
            val backLens = caps.forFacing(LensFacing.BACK)
            if (setup != null && backLens != null) {
                SweepScreen(
                    setup = setup,
                    lens = backLens,
                    shutterBottom = footer.shutterBottom,
                    viewfinder = { PhotoViewfinder(footer, it) },
                    thumbnail = { LastCaptureThumbnail(state.lastSaved, angle, vm::openGallery, vm::onThumbnailMissing) },
                    onClose = vm::closeGuided,
                    chrome = chrome,
                )
            } else {
                LaunchedEffect(mode) { vm.closeGuided() }
            }
        } else {
            PanoramaScreen(
                sphere = sphere,
                capabilities = caps,
                initialFacing = initialFacing,
                media = context.cameraMedia,
                onClose = vm::closeGuided,
                onPreview = { preview = it },
                shutterBottom = footer.shutterBottom,
                viewfinder = { PhotoViewfinder(footer, it) },
                cover = {
                    cover.Content(preview)
                    handover.Leaving()
                },
                exit = if (leaving) SeriesExit(state.zoomChips, state.shutter) else null,
                beforeRebind = { preview?.let { cover.freeze(it) } },
                switchButton = { flip ->
                    SideEffect { flipLens = flip }
                    LensSwitchButton(enabled = true, angle, switchTurn, onClick = flip)
                },
                thumbnail = {
                    LastCaptureThumbnail(state.lastSaved, angle, vm::openGallery, vm::onThumbnailMissing)
                },
                chrome = chrome,
            )
        }
    }
}

/** The 4:3 photo's place on the camera screen, so the picture and the level stand still between the two (#374). */
@Composable
private fun PhotoViewfinder(footer: CameraFooter, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(cameraTopInsets)) {
        val aspect = viewfinderAspectForWindow(viewfinderAspect(CaptureMode.PHOTO), maxWidth > maxHeight)
        val width = viewfinderWidth(maxWidth, (maxHeight - footer.dockHeight).coerceAtLeast(0.dp), aspect)
        Box(Modifier.align(Alignment.TopCenter).size(width, width / aspect), content = content)
    }
}
