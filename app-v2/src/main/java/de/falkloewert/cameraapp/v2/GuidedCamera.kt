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
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.ModeBarState
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.panorama.PanoramaScreen
import de.falkloewert.cameraapp.feature.panorama.SeriesExit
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
    val items = cameraModeItems(modes)
    // The series owns its lens (button and double tap); the arrows follow what it reports.
    val initialFacing = remember { if (sphere) LensFacing.BACK else state.lens }
    var facing by remember { mutableStateOf(initialFacing) }
    var flipLens by remember { mutableStateOf({}) }
    val switchTurn = rememberSwitchTurn(facing)
    val sheet = rememberProSheetMotion(footer.panelHeight)
    fun choose(kind: ScreenMode) {
        // A sphere is taken with the back camera. The series switches as with its own button, so the preview stays.
        if (kind == ScreenMode.SPHERE && facing != LensFacing.BACK) flipLens()
        vm.chooseGuided(kind)
    }
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    val cover = remember { SeriesCover(handover.take()) }
    preview?.let { handover.Offer(it, cover::held) }
    val band = with(LocalDensity.current) { cameraTopInsets.getTop(this).toDp() }
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        PanoramaScreen(
            sphere = sphere,
            capabilities = caps,
            initialFacing = initialFacing,
            media = LocalContext.current.cameraMedia,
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
            chrome = { busy, lens ->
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
            },
        )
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
