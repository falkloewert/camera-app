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
import androidx.compose.runtime.withFrameMillis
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
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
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
 * [pitch] and [yaw] in radians around the phone's x and y axes. The dot stays where the camera pointed at the press,
 * so it moves against the turn (left when the phone turns right) and the phone follows it back into the circle.
 */
internal fun holdStillDot(pitch: Float, yaw: Float): Offset = Offset(yaw, -pitch) / HOLD_STILL_RADIUS_RAD

/**
 * Target circle in the middle of the viewfinder, a dot that follows the gyroscope (white inside, the signal yellow
 * outside), and the seconds until saved. Shown for the whole night shot: only exposing needs the phone still (0.3 to
 * 1.2 s in a lit room on the Pixel), but the shutter waits until saved, and a circle gone after a blink looked broken.
 */
@Composable
internal fun HoldStillTarget(times: NightTimes?, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var turn by remember { mutableStateOf(Offset.Zero) }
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
                    turn += (summed - turn) * (1f - exp(-dt / HOLD_STILL_SMOOTH_S))
                }
                lastNs = event.timestamp
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (gyro != null) sensors.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sensors?.unregisterListener(listener) }
    }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) elapsedMs = withFrameMillis { it } - start
    }
    val colors = CameraAppTheme.chromeColors
    Box(modifier.size(HOLD_STILL_SIZE), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(HOLD_STILL_SIZE)) {
            val radius = HOLD_STILL_CIRCLE.toPx() / 2
            val raw = holdStillDot(pitch = turn.x, yaw = turn.y)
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
        holdStillSecondsLeft(times, elapsedMs)?.let {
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
internal fun HoldStillDoneHaptic(holdStill: Boolean) {
    val haptics = LocalHapticFeedback.current
    var wasHolding by remember { mutableStateOf(false) }
    LaunchedEffect(holdStill) {
        if (wasHolding && !holdStill) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        wasHolding = holdStill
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
