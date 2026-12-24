package de.falkloewert.cameraapp.v2

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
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

    /** True while a finger drags the sheet, also below the release threshold and at the bottom anchor. */
    var dragging by mutableStateOf(false)
        private set

    // Retain the same selection when a pull reverses direction, and keep the sheet on the finger until release.
    val visible by derivedStateOf {
        dragging || position.settledValue || position.targetValue || position.requireOffset() < heightPx
    }

    fun moveTo(open: Boolean) {
        scope.launch { position.animateTo(open, tween(FADE_MS, easing = SLIDE_EASING)) }
    }

    fun dragStarted() {
        dragging = true
    }

    fun dragEnded() {
        dragging = false
    }
}

@Composable
internal fun Modifier.proSheetDrag(sheet: ProSheetMotion, enabled: Boolean): Modifier {
    val interactions = remember { MutableInteractionSource() }
    LaunchedEffect(interactions, sheet) {
        interactions.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> sheet.dragStarted()
                is DragInteraction.Stop, is DragInteraction.Cancel -> sheet.dragEnded()
            }
        }
    }
    return anchoredDraggable(sheet.position, Orientation.Vertical, enabled = enabled, interactionSource = interactions)
}

@Composable
internal fun rememberProSheetMotion(height: Dp): ProSheetMotion {
    val heightPx = with(LocalDensity.current) { height.roundToPx().toFloat() }
    val scope = rememberCoroutineScope()
    return remember(heightPx, scope) { ProSheetMotion(heightPx, scope) }
}
