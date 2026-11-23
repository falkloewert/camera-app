package de.falkloewert.cameraapp.core.ui.rotation

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember

/**
 * Standard glyph rotation easing from `docs/DESIGN-SYSTEM.md` §5 & §7:
 * `cubic-bezier(0.2, 0, 0, 1)` over 300 ms.
 */
val GlyphRotationEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private class ContinuousAngleTracker(
    var continuousTarget: Float,
    var lastNormalizedTarget: Float,
)

/**
 * Animates a glyph rotation angle smoothly along the shortest path (`RotationPolicy`) using the
 * Pixel 300 ms `cubic-bezier(0.2, 0, 0, 1)` curve.
 */
@Composable
fun rememberAnimatedGlyphRotation(
    targetDegrees: Float,
    durationMillis: Int = RotationPolicy.GLYPH_ROTATION_DURATION_MS,
): State<Float> {
    val normalizedTarget = RotationPolicy.normalizeDegrees(targetDegrees)
    val tracker = remember {
        ContinuousAngleTracker(
            continuousTarget = normalizedTarget,
            lastNormalizedTarget = normalizedTarget,
        )
    }

    if (normalizedTarget != tracker.lastNormalizedTarget) {
        tracker.continuousTarget = RotationPolicy.nextContinuousRotation(
            currentContinuousDegrees = tracker.continuousTarget,
            targetDegrees = normalizedTarget,
        )
        tracker.lastNormalizedTarget = normalizedTarget
    }

    return animateFloatAsState(
        targetValue = tracker.continuousTarget,
        animationSpec = tween(
            durationMillis = durationMillis,
            easing = GlyphRotationEasing,
        ),
        label = "glyphRotation",
    )
}
