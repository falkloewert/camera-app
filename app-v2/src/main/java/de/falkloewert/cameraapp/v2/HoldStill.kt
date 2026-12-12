package de.falkloewert.cameraapp.v2

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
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
 * [pitch] and [yaw] in radians around the phone's x and y axes. The dot goes where the camera points, so it moves
 * up when the phone tilts up and right when it turns right.
 */
internal fun holdStillDot(pitch: Float, yaw: Float): Offset = Offset(-yaw, pitch) / HOLD_STILL_RADIUS_RAD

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
        // Turn since the press, summed from the rates; seconds are too short for the drift to matter.
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (lastNs != 0L) {
                    val dt = (event.timestamp - lastNs) / 1e9f
                    turn = Offset(turn.x + event.values[0] * dt, turn.y + event.values[1] * dt)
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
            val radius = size.minDimension * HOLD_STILL_CIRCLE_PART / 2
            val raw = holdStillDot(pitch = turn.x, yaw = turn.y)
            val inside = hypot(raw.x, raw.y) <= 1f
            // Drawn up to the edge of the box, so a big shake does not fly the dot off.
            val limit = size.minDimension / 2 / radius
            val dot = Offset(raw.x.coerceIn(-limit, limit), raw.y.coerceIn(-limit, limit)) * radius
            drawCircle(colors.primaryGlyph, radius, style = Stroke(HOLD_STILL_STROKE.toPx()))
            drawCircle(if (inside) colors.primaryGlyph else colors.levelerFocusSignal, HOLD_STILL_DOT.toPx() / 2, center + dot)
        }
        holdStillSecondsLeft(times, elapsedMs)?.let {
            Text(
                text = "$it",
                style = MaterialTheme.typography.displaySmall,
                color = colors.primaryGlyph,
                modifier = Modifier.graphicsLayer { rotationZ = glyphAngle.value },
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

/** The turn that puts the dot on the circle's edge: about 1 degree, a handheld night shot blurs beyond that. */
private const val HOLD_STILL_RADIUS_RAD = 0.0175f
private const val HOLD_STILL_CIRCLE_PART = 0.4f
private val HOLD_STILL_SIZE = 200.dp
private val HOLD_STILL_STROKE = 2.dp
private val HOLD_STILL_DOT = 14.dp
