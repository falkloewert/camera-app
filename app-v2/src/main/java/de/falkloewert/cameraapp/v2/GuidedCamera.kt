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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.ModeBarState
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.panorama.PanoramaScreen
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/** CameraScreen detaches its preview on disposal before the series opens a dedicated 4:3 session. */
@Composable
internal fun GuidedCamera(
    vm: CameraViewModel,
    state: CameraScreenState,
    mode: ScreenMode,
    modeBar: ModeBarState,
    onLeave: (PreviewView) -> Unit,
) {
    val caps by vm.capabilities.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val angle = rememberAnimatedGlyphRotation(state.glyphRotation)
    val footer = with(LocalDensity.current) {
        CameraFooter(WindowInsets.navigationBars.getBottom(this).toDp(), MaterialTheme.typography.labelSmall.lineHeight.toDp())
    }
    if (mode !in state.worldModes) {
        LaunchedEffect(mode) { vm.closeGuided() }
        return
    }
    val entry = ControlMap.entry(mode)
    val sphere = mode == ScreenMode.SPHERE
    val items = cameraModeItems(state.worldModes)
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
    // Runs before the frame that takes the series away, so its preview still has a picture to hand over.
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    LaunchedEffect(Unit) {
        vm.guided.first { it == null }
        preview?.let(onLeave)
    }
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        PanoramaScreen(
            sphere = sphere,
            capabilities = caps,
            initialFacing = initialFacing,
            media = cameraMedia,
            onClose = vm::closeGuided,
            onPreview = { preview = it },
            shutterBottom = footer.shutterBottom,
            switchButton = { flip ->
                SideEffect { flipLens = flip }
                LensSwitchButton(enabled = true, angle, switchTurn, onClick = flip)
            },
            thumbnail = {
                LastCaptureThumbnail(state.lastSaved, angle, { media ->
                    if (media.sphere) vm.showSphere(media.uri)
                    else if (!openInGallery(context, media)) vm.onViewerMissing()
                }, vm::onThumbnailMissing)
            },
            chrome = { busy, lens ->
                SideEffect { facing = lens.facing }
                val light = when {
                    lens.facing == LensFacing.FRONT -> LightKind.RING
                    lens.hasFlashUnit -> LightKind.FLASH
                    else -> null
                }
                val locks = entry.locked.filterTo(mutableSetOf()) { it != Control.DUAL || caps.supportsDual }
                val visibility = if (busy) Presence.GONE else Presence.SHOWN
                Presence(visibility, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp)) {
                    Rail(
                        rail = RailState(locked = RailLock(mode, locks, light)), filmchen = null, glyphAngle = angle,
                        onLight = {}, onNight = {}, onDual = {}, onOpenFilmchen = {}, onFilmchenBounds = {},
                        onTimer = {}, timerPicking = false, onTimerPicking = {}, onGrid = {}, onPauseTimer = {}, onSwitchLens = {},
                    )
                }
                // After the series' own handler, so Back closes the sheet first.
                BackHandler(enabled = sheet.visible && !busy) { sheet.moveTo(false) }
                LaunchedEffect(busy) { if (busy && sheet.visible) sheet.moveTo(false) }
                Presence(visibility, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footer.panelHeight).clipToBounds()) {
                    Locked(sheet.visible) {
                        Column(Modifier.fillMaxSize().graphicsLayer {
                            alpha = (sheet.position.requireOffset() / sheet.heightPx).coerceIn(0f, 1f)
                        }) {
                            ModeBar(
                                items, mode.barMode.modeBarId(), { item -> state.modeOfBarItem(item.id)?.let(vm::selectBarMode) },
                                enabled = !busy && !sheet.visible, state = modeBar,
                            )
                            GuidedDock(mode, vm::selectWorld, angle) { sheet.moveTo(true) }
                        }
                    }
                    if (sheet.visible) {
                        Box(
                            Modifier.fillMaxSize().offset { IntOffset(0, sheet.position.requireOffset().roundToInt()) }
                                .proSheetDrag(sheet, !busy),
                        ) {
                            Locked(!sheet.dragging && !sheet.position.targetValue) {
                                PanoSheet(state.worldModes.filter { it.guided }, mode, angle, ::choose) { sheet.moveTo(false) }
                            }
                        }
                    }
                }
            },
        )
    }
}

/** Same places as the camera's dock; the settings have nothing for a series. */
@Composable
private fun GuidedDock(kind: ScreenMode, onWorld: (CaptureWorld) -> Unit, angle: State<Float>, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md).padding(top = CameraSpacing.Md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.weight(1f))
        WorldSwitch(CaptureWorld.PHOTO, onWorld, angle)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            val label = ControlMap.entry(kind).label
            DockPill(
                kind.kindIcon(), label, stringResource(R.string.pano_pill, stringResource(R.string.mode_pano), label), onOpen,
                Modifier.testTag(Control.PANO_PILL.name),
            )
        }
    }
}
