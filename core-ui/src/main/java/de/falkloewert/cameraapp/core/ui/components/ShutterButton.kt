package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.R
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics

/**
 * Pure UI state of [ShutterButton].
 */
enum class ShutterButtonState {
    PhotoIdle,
    PhotoCapturing,
    /** Astro exposure with at least one frame in the stack: circle morphed to the rounded stop square (#224). */
    PhotoStop,
    VideoIdle,
    VideoRecording,
}

/**
 * Measured constants and animation parameters for [ShutterButton]
 * (`docs/DESIGN-SYSTEM.md` §6.4 & §7, Issue #28).
 */
object ShutterButtonDefaults {
    val TouchTargetSize = CameraUiMetrics.ShutterTouchTargetSize
    val OuterRingDiameter = CameraUiMetrics.ShutterOuterRingDiameter
    val OuterRingStrokeWidth = 1.dp
    val PhotoCoreDiameter = CameraUiMetrics.ShutterPhotoCoreDiameter
    val VideoCoreDiameter = CameraUiMetrics.ShutterVideoCoreDiameter
    val ModeGlyphSize = CameraUiMetrics.ShutterModeGlyphSize
    val RecordingStopSize = CameraUiMetrics.ShutterRecordingStopSize
    val RecordingStopCornerRadius = CameraUiMetrics.ShutterRecordingStopCornerRadius

    const val PRESSED_SCALE: Float = 0.92f
    const val TAP_SPRING_STIFFNESS: Float = 300f
    const val TAP_SPRING_DAMPING_RATIO: Float = 0.58f
    const val MORPH_DURATION_MS: Int = 200
    /** Material 3 disabled opacity. */
    const val DISABLED_ALPHA: Float = CameraUiMetrics.DisabledAlpha
    const val CAPTURING_ALPHA: Float = 0.78f
}

/**
 * Camera-independent shutter button implementing `docs/DESIGN-SYSTEM.md` §6.4 & §7:
 * - Translucent `#99000000` outer ring (84 dp) with a subtle contrast stroke for visibility over
 *   pure black scenes (PM-6), centered inside a 100 dp touch target.
 * - Photo idle: 64 dp white circle (`#FFFFFF`).
 * - Video idle: 62 dp red circle (`#E53935`).
 *   Slow motion and time lapse put their white 30 dp symbol on it through `centerOverlay` (#270).
 * - Video recording: animated morph into a 32 × 32 dp red rounded square (8 dp corner radius).
 * - Tap spring animation (`scale = 0.92`, stiffness `300`, damping `0.58`) plus a circular ripple as
 *   the Material 3 pressed/focused state layer.
 * - Disabled (38 % opacity) and photo-capturing states with accessible `contentDescription`.
 */
@Composable
fun ShutterButton(
    state: ShutterButtonState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    glyphRotationDegrees: Float = 0f,
    glyphAngle: State<Float>? = null,
    centerOverlay: (@Composable BoxScope.() -> Unit)? = null,
) {
    val chrome = CameraChromeColors
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isInteractive = enabled && state != ShutterButtonState.PhotoCapturing

    val resolvedDescription = contentDescription ?: when (state) {
        ShutterButtonState.PhotoIdle -> stringResource(R.string.core_ui_shutter_take_photo)
        ShutterButtonState.PhotoCapturing -> stringResource(R.string.core_ui_shutter_capturing_photo)
        ShutterButtonState.PhotoStop -> stringResource(R.string.core_ui_shutter_stop_photo)
        ShutterButtonState.VideoIdle -> stringResource(R.string.core_ui_shutter_start_video)
        ShutterButtonState.VideoRecording -> stringResource(R.string.core_ui_shutter_stop_video)
    }

    val coreScale = animateFloatAsState(
        targetValue = if (isPressed || state == ShutterButtonState.PhotoCapturing) {
            ShutterButtonDefaults.PRESSED_SCALE
        } else {
            1f
        },
        animationSpec = spring(
            dampingRatio = ShutterButtonDefaults.TAP_SPRING_DAMPING_RATIO,
            stiffness = ShutterButtonDefaults.TAP_SPRING_STIFFNESS,
        ),
        label = "shutterCoreScale",
    )

    val targetCoreSize = when (state) {
        ShutterButtonState.PhotoIdle,
        ShutterButtonState.PhotoCapturing,
        -> ShutterButtonDefaults.PhotoCoreDiameter

        ShutterButtonState.VideoIdle -> ShutterButtonDefaults.VideoCoreDiameter
        ShutterButtonState.PhotoStop, ShutterButtonState.VideoRecording -> ShutterButtonDefaults.RecordingStopSize
    }
    val coreSize by animateDpAsState(
        targetValue = targetCoreSize,
        animationSpec = tween(durationMillis = ShutterButtonDefaults.MORPH_DURATION_MS),
        label = "shutterCoreSize",
    )

    val targetCornerRadius = when (state) {
        ShutterButtonState.PhotoStop, ShutterButtonState.VideoRecording -> ShutterButtonDefaults.RecordingStopCornerRadius
        else -> targetCoreSize / 2
    }
    val cornerRadius by animateDpAsState(
        targetValue = targetCornerRadius,
        animationSpec = tween(durationMillis = ShutterButtonDefaults.MORPH_DURATION_MS),
        label = "shutterCoreCornerRadius",
    )

    val coreColor = animateColorAsState(
        targetValue = when (state) {
            ShutterButtonState.PhotoIdle,
            ShutterButtonState.PhotoCapturing,
            ShutterButtonState.PhotoStop,
            -> chrome.primaryGlyph

            ShutterButtonState.VideoIdle,
            ShutterButtonState.VideoRecording,
            -> chrome.videoAccent
        },
        animationSpec = tween(durationMillis = ShutterButtonDefaults.MORPH_DURATION_MS),
        label = "shutterCoreColor",
    )

    // Entering while the camera binds (photo <-> pano): dim from full instead of appearing dimmed.
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val contentAlpha = animateFloatAsState(
        targetValue = when {
            !entered -> 1f
            !enabled -> ShutterButtonDefaults.DISABLED_ALPHA
            state == ShutterButtonState.PhotoCapturing -> ShutterButtonDefaults.CAPTURING_ALPHA
            else -> 1f
        },
        animationSpec = tween(durationMillis = ShutterButtonDefaults.MORPH_DURATION_MS),
        label = "shutterAlpha",
    )

    val resolvedAngle = glyphAngle ?: rememberAnimatedGlyphRotation(targetDegrees = glyphRotationDegrees)

    Box(
        modifier = modifier
            .size(ShutterButtonDefaults.TouchTargetSize)
            .semantics { this.contentDescription = resolvedDescription }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(
                    bounded = false,
                    radius = ShutterButtonDefaults.OuterRingDiameter / 2,
                    color = chrome.primaryGlyph,
                ),
                enabled = isInteractive,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Outer translucent ring (84 dp) with subtle contrast stroke for pure-black scenes (PM-6)
        Box(
            modifier = Modifier
                .size(ShutterButtonDefaults.OuterRingDiameter)
                .graphicsLayer { alpha = contentAlpha.value }
                .clip(CircleShape)
                .background(chrome.shutterRowScrim)
                .border(
                    width = ShutterButtonDefaults.OuterRingStrokeWidth,
                    color = chrome.shutterContrastStroke,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            // Animated inner shutter core (photo circle / video circle / recording stop square)
            Box(
                modifier = Modifier
                    .size(coreSize)
                    .graphicsLayer {
                        val s = coreScale.value
                        scaleX = s
                        scaleY = s
                    }
                    .clip(RoundedCornerShape(cornerRadius))
                    .drawBehind { drawRect(coreColor.value) },
                contentAlignment = Alignment.Center,
            ) {
                if (centerOverlay != null) {
                    Box(
                        modifier = Modifier.graphicsLayer { rotationZ = resolvedAngle.value },
                        contentAlignment = Alignment.Center,
                        content = centerOverlay,
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun ShutterButtonStatesPreview() {
    CameraAppTheme {
        Row(
            modifier = Modifier.padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ShutterButton(state = ShutterButtonState.PhotoIdle, onClick = {})
            ShutterButton(state = ShutterButtonState.VideoIdle, onClick = {})
            ShutterButton(state = ShutterButtonState.VideoRecording, onClick = {})
            ShutterButton(state = ShutterButtonState.PhotoIdle, enabled = false, onClick = {})
        }
    }
}
