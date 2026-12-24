package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.feature.panorama.PanoramaScreen

/** CameraScreen detaches its preview on disposal before the series opens a dedicated 4:3 session. */
@Composable
internal fun GuidedCamera(vm: CameraViewModel, state: CameraScreenState, mode: ScreenMode) {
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
    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        key(mode) {
            PanoramaScreen(
                sphere = sphere,
                capabilities = caps,
                initialFacing = if (sphere) LensFacing.BACK else state.lens,
                media = cameraMedia,
                onClose = vm::closeGuided,
                shutterBottom = footer.shutterBottom,
                switchButton = { flip ->
                    FilledTonalIconButton(onClick = flip, modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.LENS_SWITCH.name)) {
                        Icon(painterResource(R.drawable.ic_flip_camera), stringResource(R.string.switch_camera),
                            Modifier.graphicsLayer { rotationZ = angle.value })
                    }
                },
                thumbnail = {
                    LastCaptureThumbnail(state.lastSaved, angle, { media ->
                        if (media.sphere) vm.showSphere(media.uri)
                        else if (!openInGallery(context, media)) vm.onViewerMissing()
                    }, vm::onThumbnailMissing)
                },
                chrome = { busy, lens ->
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
                    Presence(visibility, Modifier.align(Alignment.BottomCenter).height(footer.panelHeight)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            ModeBar(items, mode.modeBarId(), { item ->
                                state.worldModes.find { it.modeBarId() == item.id }?.let(vm::selectBarMode)
                            }, enabled = !busy)
                            Spacer(Modifier.height(16.dp))
                            WorldSwitch(CaptureWorld.PHOTO, vm::selectWorld, angle)
                        }
                    }
                },
            )
        }
    }
}
