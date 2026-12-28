package de.falkloewert.cameraapp.core.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A 48 dp icon button that fires [onStep] on press and repeats while held, accelerating from [initialRepeatMs] down
 * to [minRepeatMs] after [startDelayMs]. [onRepeatStart] runs once when holding turns into repeating, [onRepeatEnd]
 * always runs when the gesture ends (also on cancel).
 */
@Composable
fun RepeatButton(
    @DrawableRes icon: Int,
    description: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    startDelayMs: Long = 400L,
    initialRepeatMs: Long = startDelayMs,
    minRepeatMs: Long = 50L,
    onRepeatStart: () -> Unit = {},
    onRepeatEnd: () -> Unit = {},
    onStep: () -> Unit,
) {
    val step by rememberUpdatedState(onStep)
    val live by rememberUpdatedState(enabled)
    val startRepeat by rememberUpdatedState(onRepeatStart)
    val endRepeat by rememberUpdatedState(onRepeatEnd)
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .alpha(if (enabled) 1f else CameraUiMetrics.DisabledAlpha)
            .semantics {
                contentDescription = description
                role = Role.Button
                if (enabled) onClick { step(); true } else disabled()
            }
            .pointerInput(startDelayMs, initialRepeatMs, minRepeatMs) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!live) return@awaitEachGesture
                        down.consume()
                        var repeating = false
                        val repeat = launch {
                            step()
                            delay(startDelayMs)
                            if (!live) return@launch
                            repeating = true
                            startRepeat()
                            var wait = initialRepeatMs
                            while (live) {
                                step()
                                delay(wait)
                                wait = (wait * 3 / 4).coerceAtLeast(minRepeatMs)
                            }
                        }
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            repeat.cancel()
                            if (repeating) endRepeat()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint)
    }
}
