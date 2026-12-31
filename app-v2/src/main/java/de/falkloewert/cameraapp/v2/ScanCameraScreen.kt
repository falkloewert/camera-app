package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.capability.LensFacing
import de.falkloewert.cameraapp.core.ui.components.*
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.scan.ScanFeature

@Composable
internal fun scanFooter() = with(LocalDensity.current) {
    CameraFooter(WindowInsets.navigationBars.getBottom(this).toDp(), MaterialTheme.typography.labelSmall.lineHeight.toDp())
}

@Composable
internal fun ScanCameraScreen(vm: CameraViewModel, state: CameraScreenState, scans: ScanFeature, bar: ModeBarState, update: Boolean) {
    val caps by vm.capabilities.collectAsStateWithLifecycle()
    val lens = caps.forFacing(LensFacing.BACK)
    if (ScreenMode.SCAN !in state.worldModes || lens == null) {
        LaunchedEffect(Unit) { if (vm.guided.value == ScreenMode.SCAN) vm.closeGuided() }
        return
    }
    val shown = state.toward(ScreenMode.SCAN, lens, caps.supportsDual).copy(
        series = null, canOpenSettings = true, showHelp = true, nightPill = null, canOpenPro = false, photoDockBinding = false,
    )
    val footer = scanFooter()
    val band = with(LocalDensity.current) { cameraTopInsets.getTop(this).toDp() }
    val sheet = rememberProSheetMotion(footer.panelHeight)
    val angle = rememberAnimatedGlyphRotation(state.glyphRotation)
    val haptic = LocalHapticFeedback.current
    val label = stringResource(R.string.open_scans)
    scans.Preview(onBack = vm::closeGuided) { ready, start, settings ->
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            Spacer(Modifier.fillMaxWidth().height(band).background(Color.Black))
            HelpButton(shown, update, angle, Modifier.align(Alignment.TopEnd).offset(y = helpButtonTop(band)), vm::openHelp)
            Rail(shown.rail, null, angle, {}, {}, {}, {}, {}, {}, null, {}, {}, {}, {},
                modifier = Modifier.align(Alignment.TopEnd).padding(top = railTop(band), end = 8.dp))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footer.zoomTop)
                .background(Brush.verticalGradient(listOf(Color.Transparent, CameraChromeColors.shutterRowScrim))))
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = footer.shutterBottom)
                .padding(horizontal = 16.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                IconButton(vm::openScans, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))
                    .background(CameraChromeColors.overlayContainer).semantics { contentDescription = label }) {
                    if (scans.hasScans) scans.Thumbnail() else Icon(painterResource(R.drawable.ic_scan), null)
                }
                ShutterButton(ShutterButtonState.PhotoIdle, onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    start()
                }, enabled = ready, contentDescription = stringResource(R.string.start_scan), centerOverlay = {
                    Icon(painterResource(R.drawable.ic_scan), null, Modifier.size(28.dp).graphicsLayer {
                        rotationZ = angle.value
                    }, tint = Color.Black)
                })
                Spacer(Modifier.size(56.dp))
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footer.panelHeight).background(Color.Black)) {
                ModeBar(cameraModeItems(state.worldModes), ScreenMode.SCAN.modeBarId(),
                    { state.modeOfBarItem(it.id)?.let(vm::selectBarMode) }, enabled = true, state = bar)
                Dock(shown, angle, settings, sheet, vm, onOpenPanel = {})
            }
        }
    }
}
