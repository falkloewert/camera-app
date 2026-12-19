package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One pair of anchors for the dock opener, the sheet and animated taps. No modal window over the shutter. */
internal class ProSheetMotion(val heightPx: Float, private val scope: CoroutineScope) {
    val position = AnchoredDraggableState(
        initialValue = false,
        anchors = DraggableAnchors {
            true at 0f
            false at heightPx
        },
    )

    // Retain the same selection when a pull reverses direction, until the sheet is fully closed.
    val visible by derivedStateOf {
        position.settledValue || position.targetValue || position.requireOffset() < heightPx
    }

    fun moveTo(open: Boolean) {
        scope.launch { position.animateTo(open, tween(FADE_MS, easing = SLIDE_EASING)) }
    }
}

internal fun Modifier.proSheetDrag(sheet: ProSheetMotion, enabled: Boolean) =
    anchoredDraggable(sheet.position, Orientation.Vertical, enabled = enabled)

@Composable
internal fun rememberProSheetMotion(height: Dp): ProSheetMotion {
    val heightPx = with(LocalDensity.current) { height.roundToPx().toFloat() }
    val scope = rememberCoroutineScope()
    return remember(heightPx, scope) { ProSheetMotion(heightPx, scope) }
}
