package de.falkloewert.cameraapp.v2

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LifecycleStartEffect
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.Level
import de.falkloewert.cameraapp.core.ui.components.LevelReading
import de.falkloewert.cameraapp.core.ui.components.LevelSense
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

/** Slower than this counts as held still; a hand that aims stays below. Degrees per second. */
private const val LEVEL_STILL = 10f
private const val LEVEL_STILL_NS = 200_000_000L

/** Only a real swing takes the level away again, and only if it lasts: a wobble or straightening the picture must not. */
private const val LEVEL_SWING = 40f
private const val LEVEL_SWING_NS = 600_000_000L

/** Around the horizon the level comes within the first angle and goes beyond the second. */
private const val LEVEL_NEAR = 20f
private const val LEVEL_FAR = 30f
private const val LEVEL_SMOOTH_S = 0.12f

/**
 * When the level shows in the normal modes, like Google Camera: once the phone is held still, near the horizon or
 * looking straight down. In between it means nothing, so it leaves at once and needs a new rest to come back.
 * A tap to focus is a picture about to be taken: then it comes without a rest and no swing takes it away.
 */
internal class LevelGate {
    var shown = false
        private set
    private var down = false
    private var speed = 0f
    private var last = 0L
    private var stillSince: Long? = null
    private var swingSince: Long? = null

    /**
     * One sensor sample at [nanos]: how the phone is held and how far it [turned] since the one before, in degrees.
     * [focusing] while the focus ring or its sliders are there.
     */
    fun update(reading: LevelReading, turned: Float, nanos: Long, focusing: Boolean = false): Boolean {
        val dt = (nanos - last) / 1e9f
        last = nanos
        // First sample, or the sensor was off: nothing known about the time between.
        if (dt <= 0f || dt > 0.5f) {
            speed = LEVEL_SWING
            stillSince = null
            swingSince = null
        } else {
            speed += (turned / dt - speed) * (1f - exp(-dt / LEVEL_SMOOTH_S))
        }
        val looksDown = reading.steep && reading.pitch < 0
        val reach = if (shown || focusing) LEVEL_FAR else LEVEL_NEAR
        val near = !reading.steep && abs(reading.pitch) <= reach && abs(reading.roll) <= reach
        if (!(looksDown || near) || shown && looksDown != down) {
            shown = false
            stillSince = null
            swingSince = null
            return false
        }
        stillSince = if (speed < LEVEL_STILL) stillSince ?: nanos else null
        swingSince = if (speed > LEVEL_SWING && !focusing) swingSince ?: nanos else null
        val since = if (shown) swingSince else stillSince
        if (focusing) {
            shown = true
        } else if (since != null && nanos - since >= if (shown) LEVEL_SWING_NS else LEVEL_STILL_NS) {
            shown = !shown
        }
        down = looksDown
        return shown
    }
}

/**
 * Angle between two attitudes given as unit quaternions, in degrees. By their distance, not their product: the arc
 * cosine near 1 would turn rounding into degrees per second.
 */
internal fun turnBetween(a: FloatArray, b: FloatArray): Float {
    var minus = 0f
    var plus = 0f
    for (i in 0..3) {
        minus += (a[i] - b[i]) * (a[i] - b[i])
        plus += (a[i] + b[i]) * (a[i] + b[i])
    }
    return Math.toDegrees(2.0 * sqrt(min(minus, plus))).toFloat()
}

/** The level over the live viewfinder, shown by [LevelGate] while [active]. Without the sensor there is none. */
@Composable
internal fun ViewfinderLevel(active: Boolean, front: Boolean, focusing: Boolean, modifier: Modifier = Modifier) {
    val focus by rememberUpdatedState(focusing)
    val view = LocalView.current
    // Stands still while the level fades out.
    var reading by remember { mutableStateOf<LevelReading?>(null) }
    var shown by remember { mutableStateOf(false) }
    LifecycleStartEffect(active, front) {
        val sensors = view.context.getSystemService(SensorManager::class.java).takeIf { active }
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val sense = LevelSense()
        val gate = LevelGate()
        val matrix = FloatArray(9)
        var before = FloatArray(4)
        var now = FloatArray(4)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                SensorManager.getQuaternionFromVector(now, event.values)
                val held = sense.read(matrix[6], matrix[7], matrix[8], front, view.display?.rotation ?: 0)
                shown = gate.update(held, turnBetween(before, now), event.timestamp, focus)
                if (shown) reading = held
                before = now.also { now = before }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) sensors?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onStopOrDispose {
            sensors?.unregisterListener(listener)
            shown = false
        }
    }
    AnimatedVisibility(shown, modifier, enter = fadeIn(tween(FADE_MS)), exit = fadeOut(tween(FADE_MS))) {
        reading?.let {
            // Line and cross never change over here, see [LevelGate]. Even if one comes while the other still fades.
            key(it.steep) {
                Level(it, Modifier.fillMaxSize().testTag(Control.LEVEL.name)) {
                    if (shown) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
            }
        }
    }
}
