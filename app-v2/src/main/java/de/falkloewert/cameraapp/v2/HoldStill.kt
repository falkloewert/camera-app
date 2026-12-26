package de.falkloewert.cameraapp.v2

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.camera.NightTimes
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Whole seconds left until the night shot is saved after [elapsedMs] (exposing, processing, saving, as the ring
 * expects them), counting down to 1; null without an estimate or once over (the circle stays until saved).
 */
internal fun holdStillSecondsLeft(times: NightTimes?, elapsedMs: Long): Int? {
    val left = nightTotalMs(times ?: return null) - elapsedMs
    return if (left > 0) ceil(left / 1000.0).toInt() else null
}

/**
 * Where the dot sits for the turn since the press, in units of the target circle's radius (1 = on its edge):
 * [pitch] and [yaw] in radians around the phone's x and y axes. The phone follows it back into the circle: left when
 * the phone turns right; the vertical sign was flipped once by feel on the Pixel (#142). The [front] camera looks the
 * other way and its preview is a mirror: there the picture, and with it the dot, runs the other way on both axes.
 */
internal fun holdStillDot(pitch: Float, yaw: Float, front: Boolean): Offset =
    Offset(yaw, pitch) / if (front) -HOLD_STILL_RADIUS_RAD else HOLD_STILL_RADIUS_RAD

/**
 * Target circle in the middle of the viewfinder, a dot that follows the gyroscope (white inside, the signal yellow
 * outside), and the seconds until saved. Shown for the whole night shot: only exposing needs the phone still (0.3 to
 * 1.2 s in a lit room on the Pixel), but the shutter waits until saved, and a circle gone after a blink looked broken.
 */
@Composable
internal fun HoldStillTarget(times: NightTimes?, front: Boolean, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val turn = remember { mutableStateOf(Offset.Zero) }
    DisposableEffect(Unit) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val gyro = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        var lastNs = 0L
        var summed = Offset.Zero
        // Turn since the press, summed from the rates. It slowly leaks back to the middle (a steady drift does not
        // pile up), and the shown value follows smoothed, so hand tremor does not shake the dot.
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (lastNs != 0L) {
                    val dt = (event.timestamp - lastNs) / 1e9f
                    summed = Offset(summed.x + event.values[0] * dt, summed.y + event.values[1] * dt) * exp(-dt / HOLD_STILL_LEAK_S)
                    val current = turn.value
                    turn.value = current + (summed - current) * (1f - exp(-dt / HOLD_STILL_SMOOTH_S))
                }
                lastNs = event.timestamp
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (gyro != null) sensors.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sensors?.unregisterListener(listener) }
    }
    val startedAtMs = remember { monotonicMillis() }
    var secondsLeft by remember(times) {
        mutableStateOf(holdStillSecondsLeft(times, (monotonicMillis() - startedAtMs).coerceAtLeast(0L)))
    }
    LaunchedEffect(times) {
        val activeTimes = times ?: return@LaunchedEffect
        val total = nightTotalMs(activeTimes)
        while (true) {
            val elapsed = (monotonicMillis() - startedAtMs).coerceAtLeast(0L)
            val next = holdStillSecondsLeft(activeTimes, elapsed)
            secondsLeft = next
            if (next == null) break
            val remainingMs = total - elapsed
            val msUntilNextTick = ((remainingMs - 1L) % 1_000L) + 1L
            delay(msUntilNextTick.coerceIn(50L, 1_000L))
        }
    }
    val colors = CameraChromeColors
    Box(modifier.size(HOLD_STILL_SIZE), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(HOLD_STILL_SIZE)) {
            val radius = HOLD_STILL_CIRCLE.toPx() / 2
            val offset = turn.value
            val raw = holdStillDot(pitch = offset.x, yaw = offset.y, front = front)
            val inside = hypot(raw.x, raw.y) <= 1f
            // At most a few radii out, so a big shake does not fly the dot off.
            val dot = raw * radius
            val far = dot.getDistance()
            val maxFar = radius * HOLD_STILL_MAX_RADII
            drawCircle(colors.primaryGlyph, radius, style = Stroke(HOLD_STILL_STROKE.toPx()))
            drawCircle(
                if (inside) colors.primaryGlyph else colors.levelerFocusSignal,
                HOLD_STILL_DOT.toPx() / 2,
                center + if (far > maxFar) dot * (maxFar / far) else dot,
            )
        }
        // Below the circle, the circle itself stays small like Google Camera's.
        secondsLeft?.let {
            Text(
                text = "$it",
                style = MaterialTheme.typography.titleLarge,
                color = colors.primaryGlyph,
                modifier = Modifier.offset(y = HOLD_STILL_SECONDS_BELOW).graphicsLayer { rotationZ = glyphAngle.value },
            )
        }
    }
}

/** A short buzz when the night shot is over and the phone may move. */
@Composable
internal fun HoldStillDoneHaptic(holdStill: Boolean, triggerSeq: Long = 0L) {
    val haptics = LocalHapticFeedback.current
    var wasHolding by remember { mutableStateOf(false) }
    var startedTrigger by remember { mutableLongStateOf(triggerSeq) }
    LaunchedEffect(holdStill, triggerSeq) {
        if (holdStill) {
            if (!wasHolding) startedTrigger = triggerSeq
            wasHolding = true
            return@LaunchedEffect
        }
        // Only a saved night photo fires its PHOTO trigger; a canceled one ends just as silently.
        if (wasHolding && triggerSeq != startedTrigger) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        wasHolding = false
    }
}

/** The turn that puts the dot on the circle's edge: 1.5 degrees (1 was too nervous on the Pixel, #142). */
private const val HOLD_STILL_RADIUS_RAD = 0.026f
/** How fast the shown dot follows the gyro, and how fast a held turn leaks back to the middle. */
private const val HOLD_STILL_SMOOTH_S = 0.15f
private const val HOLD_STILL_LEAK_S = 4f
private const val HOLD_STILL_MAX_RADII = 3f
private val HOLD_STILL_SIZE = 120.dp
/** Circle and dot measured from Google Camera's night shot on the Pixel 9 Pro: about 24 and 14 dp. */
private val HOLD_STILL_CIRCLE = 24.dp
private val HOLD_STILL_STROKE = 1.5.dp
private val HOLD_STILL_DOT = 14.dp
private val HOLD_STILL_SECONDS_BELOW = 36.dp
