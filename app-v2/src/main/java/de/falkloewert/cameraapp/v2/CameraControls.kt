package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.core.ui.components.CameraModeItem
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.ShutterButton
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonDefaults
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.components.ZoomControl
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.roundToInt

@Composable
internal fun cameraModeItems(modes: List<ScreenMode>): List<CameraModeItem> {
    val photo = stringResource(R.string.mode_photo)
    val video = stringResource(R.string.mode_video)
    val slowMotion = stringResource(R.string.mode_slow_motion)
    val timeLapse = stringResource(R.string.mode_time_lapse)
    val night = stringResource(R.string.night_mode)
    val astro = stringResource(R.string.mode_astro)
    return remember(modes, photo, night, astro, video, slowMotion, timeLapse) {
        modeBarItems(modes) {
            when (it) {
                ScreenMode.PHOTO, ScreenMode.DUAL_PHOTO -> photo
                ScreenMode.NIGHT -> night
                ScreenMode.ASTRO -> astro
                ScreenMode.PANORAMA, ScreenMode.SPHERE -> ControlMap.entry(it).label
                ScreenMode.VIDEO, ScreenMode.DUAL_VIDEO -> video
                ScreenMode.SLOW_MOTION -> slowMotion
                ScreenMode.TIME_LAPSE -> timeLapse
            }
        }
    }
}

/** Zoom buttons, mode selector and the shutter row on a bottom scrim. */
@Composable
internal fun Controls(
    viewModel: CameraViewModel,
    state: CameraScreenState,
    glyphAngle: State<Float>,
    switchTurn: State<Float>,
    onOpenSettings: () -> Unit,
    panel: ProPanelState?,
    sheet: ProSheetMotion,
    session: ProPanelState?,
    onOpenPanel: (Control) -> Unit,
    onPanelHint: (String) -> Unit,
    footer: CameraFooter,
    pinching: Boolean,
    onThumbnailBounds: (Rect) -> Unit,
    filmchenOn: Boolean,
    tipPicker: AstroTipPicker,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scrim = CameraChromeColors.shutterRowScrim
    val modeItems = cameraModeItems(state.worldModes)

    val selectedTile = session?.selected
    val nightTab = panel != null && selectedTile == Control.PRO_NIGHT &&
        ControlMap.allows(state.screenMode, Control.NIGHT_SETTING)
    val speedTab = panel != null && selectedTile == Control.PRO_SPEED &&
        ControlMap.allows(state.screenMode, Control.SPEED_SETTING)
    val lengthTab = panel != null && selectedTile == Control.PRO_LENGTH &&
        ControlMap.allows(state.screenMode, Control.LENGTH_SETTING)
    val specialTile = selectedTile == Control.PRO_NIGHT || selectedTile == Control.PRO_SPEED || selectedTile == Control.PRO_LENGTH
    val ruler = session?.takeIf { !specialTile }?.let {
        state.ruler(it.selected) ?: proTiles.firstNotNullOfOrNull(state::ruler)
    }
    val activeTile = if (specialTile) selectedTile else ruler?.control
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(footer.zoomTop + CameraSpacing.MinTouchTarget + CameraSpacing.Sm + CameraSpacing.Xl)
            .background(Brush.verticalGradient(listOf(Color.Transparent, scrim))),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // Both pills end at the same baseline. The value grows above it. Keep the incoming touch target on top.
        Box(Modifier.padding(bottom = footer.zoomBottom), contentAlignment = Alignment.BottomCenter) {
            FadeAway(
                state.zoomChips.takeIf { panel == null && it.isNotEmpty() },
                Modifier.zIndex(if (panel == null) 1f else 0f),
            ) { chips ->
                Tagged(Control.ZOOM) {
                    ZoomControl(
                        chips = chips,
                        range = state.zoomRange.min..state.zoomRange.max,
                        onZoom = viewModel::setZoom,
                        pinching = pinching,
                        // The microphone would pick up the ticks.
                        haptics = !state.isRecording,
                        glyphAngle = glyphAngle,
                    )
                }
            }
            FadeAway(ruler.takeIf { panel != null }) { value ->
                ProRuler(value, state.adjustmentBadge) { step ->
                    if (value.control == Control.PRO_BRIGHTNESS) viewModel.setExposure(step)
                    else viewModel.setWarmth(step.toFloat() / WARMTH_STEPS)
                }
            }
            FadeAway(true.takeIf { nightTab }) {
                Tagged(Control.NIGHT_SETTING) {
                    NightSettingPill(
                        setting = state.nightChoice ?: NightSetting.OFF,
                        onSelect = viewModel::selectNightSetting,
                    )
                }
            }
            FadeAway(state.speedPill.takeIf { speedTab && state.speedChoices.isNotEmpty() }) { pill ->
                Tagged(Control.SPEED_SETTING) {
                    SpeedSettingControl(
                        mode = state.screenMode,
                        choices = state.speedChoices,
                        activeFactor = pill.factor,
                        enabled = !state.isRecording,
                        onSelect = { choice ->
                            when {
                                choice.auto -> viewModel.setTimeLapseAuto()
                                state.screenMode == ScreenMode.SLOW_MOTION -> choice.rateFps?.let(viewModel::setSlowMotionRate)
                                else -> choice.factor?.let(viewModel::setTimeLapseFactor)
                            }
                        },
                        onTimeLapseFactor = viewModel::setTimeLapseFactor,
                    )
                }
            }
            FadeAway(state.timeLapseLength.takeIf { lengthTab }) { length ->
                Tagged(Control.LENGTH_SETTING) {
                    LengthSettingControl(
                        length = length,
                        enabled = !length.locked && !state.isRecording,
                        onMode = viewModel::setTimeLapseLengthMode,
                        onDuration = { viewModel.setTimeLapseLength(length.mode, it) },
                    )
                }
            }
            FadeAway(
                state.astroNotice,
                durationMs = if (state.astroNotice == AstroNotice.SHAKE) FADE_MS else ASTRO_TIP_FADE_MS,
            ) { notice -> AstroNoticePill(notice, state.astroCapture?.totalMs ?: 0L, tipPicker) }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = footer.shutterBottom).padding(horizontal = CameraSpacing.Md),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Like the lens switch: what a recording cannot use leaves, the space stays.
            // Pause and thumbnail share the place and cross-fade; the one on its way out is locked.
            Box(contentAlignment = Alignment.Center) {
                Presence(state.fixed(!state.isRecording && !state.dimmed && !state.astroRunning)) {
                    LastCaptureThumbnail(
                        media = state.lastSaved,
                        glyphAngle = glyphAngle,
                        onClick = { media ->
                            if (media.sphere) viewModel.showSphere(media.uri)
                            else if (!viewModel.openFilmchenOf(media.uri) && !openInGallery(context, media)) viewModel.onViewerMissing()
                        },
                        onMissing = viewModel::onThumbnailMissing,
                        modifier = Modifier.onGloballyPositioned { onThumbnailBounds(it.boundsInRoot()) },
                    )
                }
                Presence(if (state.showPause) Presence.SHOWN else Presence.GONE) {
                    PauseButton(
                        paused = state.isPaused,
                        counting = state.countdown != null,
                        enabled = !state.isStopping,
                        glyphAngle = glyphAngle,
                        onClick = viewModel::onPauseResume,
                    )
                }
            }
            Box(contentAlignment = Alignment.Center) {
                val astroCapture = state.astroCapture
                val astroAbortX = state.astroWaiting || state.astroCountdown != null ||
                    (astroCapture != null && astroCapture.framesDone == 0 && !astroCapture.saving)
                val astroStop = astroCapture != null && astroCapture.framesDone > 0 && !astroCapture.saving
                val astroIdle = state.screenMode == ScreenMode.ASTRO && astroCapture == null && !astroAbortX
                val modeGlyph = state.shutterModeGlyph()
                val astroDescription = when {
                    astroAbortX -> R.string.astro_cancel
                    astroStop -> R.string.astro_stop_save
                    astroIdle -> R.string.astro_start
                    else -> null
                }
                ShutterButton(
                    state = state.shutter,
                    onClick = viewModel::onShutter,
                    enabled = state.shutterEnabled,
                    glyphRotationDegrees = state.glyphRotation,
                    contentDescription = when {
                        astroDescription != null -> stringResource(astroDescription)
                        state.countdown != null -> stringResource(R.string.shutter_cancel_countdown)
                        state.holdStill -> stringResource(R.string.night_cancel)
                        else -> null
                    },
                    // The cross: a tap cancels the running self-timer (#159) or the astro wait (#224). The moon: this
                    // photo runs night and takes seconds (like Google Camera, #142). The stars: astro mode is ready;
                    // slow motion and time lapse show their own symbol until they record (#270); otherwise the film
                    // mark while the capture goes into a Filmchen (#152); moon, stars and mode symbol win.
                    centerOverlay = when {
                        state.countdown != null || astroAbortX || state.holdStill -> {
                            // White on the red video shutter (#180) and on the red stop of a paused recording (#197).
                            val tint = if (state.shutter == ShutterButtonState.PhotoIdle) Color.Black else Color.White
                            { Icon(painterResource(R.drawable.ic_close), contentDescription = null, tint = tint, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        astroIdle -> {
                            { Icon(painterResource(R.drawable.ic_astro), contentDescription = null, tint = Color.Black, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        state.nightShutter -> {
                            { Icon(painterResource(R.drawable.ic_night), contentDescription = null, tint = Color.Black, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        modeGlyph != null -> {
                            {
                                Icon(
                                    painterResource(modeGlyph), contentDescription = null, tint = Color.White,
                                    modifier = Modifier.size(ShutterButtonDefaults.ModeGlyphSize),
                                )
                            }
                        }
                        filmchenOn && state.shutter != ShutterButtonState.VideoRecording && state.shutter != ShutterButtonState.PhotoStop -> {
                            val tint = if (state.shutter == ShutterButtonState.VideoIdle) Color.White else Color.Black
                            { Icon(painterResource(R.drawable.ic_filmchen), contentDescription = null, tint = tint, modifier = Modifier.size(SHUTTER_GLYPH)) }
                        }
                        else -> null
                    },
                )
                // Night shot: the ring runs round the shutter until the photo is saved; same while a clip is finished.
                // Each night shot gets a fresh ring; it stays until it has filled up after the photo is saved.
                var nightRing by remember { mutableIntStateOf(0) }
                var nightRingFilling by remember { mutableStateOf(false) }
                var nightRingStartTrigger by remember { mutableLongStateOf(0L) }
                LaunchedEffect(state.holdStill) {
                    if (state.holdStill) {
                        nightRing++
                        nightRingFilling = true
                        nightRingStartTrigger = state.triggerSeq
                    } else if (nightRingFilling && state.triggerSeq == nightRingStartTrigger) {
                        // Canceled or failed: the ring disappears instead of filling up as if the photo were saved.
                        nightRingFilling = false
                    }
                }
                if (nightRingFilling) {
                    key(nightRing) {
                        NightCaptureRing(state.captureProgress, state.nightTimes, saved = !state.holdStill) { nightRingFilling = false }
                    }
                }
                state.astroCapture?.let { capture ->
                    AstroCaptureRing(if (capture.saving) 1f else capture.progress)
                }
                if (state.isStopping) StoppingRing()
                // The first value of a countdown is its length; kept until the countdown ends.
                val countdownLength = remember(state.countdown == null) { state.countdown }
                if (state.countdown != null && countdownLength != null) CountdownRing(countdownLength)
            }
            // While recording the lens switch moves up into the rail and the photo button takes its place (#195); slow
            // motion and time lapse have neither, the place stays empty. Like pause and thumbnail they cross-fade.
            Box(contentAlignment = Alignment.Center) {
                Presence(state.fixed(!state.dimmed && !state.isRecording && !state.astroRunning)) {
                    FilledTonalIconButton(
                        onClick = viewModel::switchLens,
                        enabled = state.canSwitchLens,
                        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.LENS_SWITCH.name),
                        // See-through like the zoom pill (Falk 2026-12-23).
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = overlayContainer(),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            disabledContainerColor = overlayContainer(),
                        ),
                    ) {
                        SwitchArrows(36.dp, glyphAngle, switchTurn)
                    }
                }
                Presence(if (state.videoPhoto != null) Presence.SHOWN else Presence.GONE) {
                    VideoPhotoButton(enabled = state.videoPhoto == true, glyphAngle = glyphAngle, onClick = viewModel::onVideoPhoto)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(footer.panelHeight).clipToBounds()) {
            // The opener stays attached throughout an upward drag. The revealed dock cannot receive stray taps.
            Locked(sheet.visible) {
                Column(Modifier.fillMaxSize().graphicsLayer {
                    alpha = (sheet.position.requireOffset() / sheet.heightPx).coerceIn(0f, 1f)
                }) {
                    Presence(state.fixed(state.modeBarVisible, exists = modeItems.isNotEmpty()), Modifier.height(CameraUiMetrics.ModeBarHeight)) {
                        ModeBar(
                            modes = modeItems,
                            selectedModeId = state.screenMode.modeBarId(),
                            onModeSelected = { item ->
                                state.worldModes.firstOrNull { it.modeBarId() == item.id }?.let(viewModel::selectBarMode)
                            },
                            enabled = state.modeBarVisible && panel == null,
                        )
                    }
                    Dock(state, glyphAngle, onOpenSettings, sheet, viewModel, onOpenPanel)
                }
            }
            if (session != null) {
                Box(
                    Modifier.fillMaxSize()
                        .offset { IntOffset(0, sheet.position.requireOffset().roundToInt()) }
                        .proSheetDrag(sheet, state.proSheetAllowed),
                ) {
                    Locked(panel == null) {
                        ProPanel(session, state, activeTile, glyphAngle, { sheet.moveTo(false) }, viewModel::resetAdjustments, onPanelHint)
                    }
                }
            }
        }
    }
}

/** The symbol on the idle red shutter (#270); a recording shows the bare stop square, plain video the bare core. */
@DrawableRes
internal fun CameraScreenState.shutterModeGlyph(): Int? = when {
    shutter != ShutterButtonState.VideoIdle -> null
    screenMode == ScreenMode.SLOW_MOTION -> CoreUiR.drawable.ic_shutter_slow_motion
    screenMode == ScreenMode.TIME_LAPSE -> CoreUiR.drawable.ic_shutter_time_lapse
    else -> null
}

/** Fixed bottom controls keep their space even when temporarily unavailable. */
internal fun CameraScreenState.fixed(shown: Boolean, exists: Boolean = true) = when {
    shown -> Presence.SHOWN
    dimmed && exists -> Presence.DIMMED
    else -> Presence.GONE
}

private val SHUTTER_GLYPH = 28.dp
