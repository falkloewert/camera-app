package de.falkloewert.cameraapp.v2

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonDefaults
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlin.math.abs
import kotlin.math.sqrt

/** Plays the astro countdown beep, respecting the system's silent/vibrate mode and media volume. */
internal class AstroTonePlayer(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var tone: ToneGenerator? = null

    private fun audible(): Boolean {
        val manager = audioManager ?: return false
        if (manager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        if (manager.isStreamMute(AudioManager.STREAM_MUSIC)) return false
        return manager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
    }

    fun play() {
        if (!audible()) return
        val generator = tone ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 85) }.getOrNull()?.also { tone = it } ?: return
        generator.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
    }

    fun release() {
        tone?.release()
        tone = null
    }
}

/** One beep for each second of the astro countdown; silent in silent/vibrate mode or with media muted (#224). */
@Composable
internal fun AstroCountdownTone(countdown: Int?) {
    val context = LocalContext.current
    val player = remember { AstroTonePlayer(context) }
    DisposableEffect(player) { onDispose(player::release) }
    LaunchedEffect(countdown) {
        if (countdown != null) player.play()
    }
}

/**
 * Feeds gyroscope radius (rad/s) and linear acceleration deviation (m/s²) into [onMotion] while [active]. Sensors
 * are registered only while the astro mode is in use.
 */
@Composable
internal fun AstroMotionSource(active: Boolean, onMotion: (omega: Float, accel: Float) -> Unit) {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onMotion)
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose {}
        val sensors = context.getSystemService(SensorManager::class.java) ?: return@DisposableEffect onDispose {}
        val gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val linear = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val accelSensor = linear ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val usesGravity = linear == null
        var omega = 0f
        var accel = 0f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val v = event.values
                when (event.sensor.type) {
                    Sensor.TYPE_GYROSCOPE -> {
                        omega = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                        latest(omega, accel)
                    }
                    Sensor.TYPE_LINEAR_ACCELERATION -> {
                        accel = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                        latest(omega, accel)
                    }
                    Sensor.TYPE_ACCELEROMETER -> if (usesGravity) {
                        val magnitude = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                        accel = abs(magnitude - SensorManager.GRAVITY_EARTH)
                        latest(omega, accel)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (gyro != null) sensors.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        if (accelSensor != null) sensors.registerListener(listener, accelSensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose {
            sensors.unregisterListener(listener)
        }
    }
}

/** Centered hint while the astro mode waits for the phone to rest (#224). */
@Composable
internal fun AstroWaitingHint(modifier: Modifier = Modifier) {
    val description = stringResource(R.string.astro_waiting_description)
    val colors = CameraChromeColors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.overlayContainer,
        modifier = modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = description
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Lg, vertical = CameraSpacing.Md),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_astro), null, tint = colors.primaryGlyph, modifier = Modifier.size(24.dp))
            Text(
                stringResource(R.string.astro_waiting_hint),
                style = MaterialTheme.typography.titleMedium,
                color = colors.primaryGlyph,
            )
        }
    }
}

/** The 3 s countdown before the astro exposure starts, in the self-timer's circular look. */
@Composable
internal fun AstroCountdownOverlay(seconds: Int, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.astro_countdown_description, seconds)
    Surface(
        shape = CircleShape,
        color = overlayContainer(),
        modifier = modifier
            .graphicsLayer { rotationZ = glyphAngle.value }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = description
            },
    ) {
        Text(
            text = "$seconds",
            style = MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = CameraSpacing.Xl, vertical = CameraSpacing.Md),
        )
    }
}

/** Large elapsed timer of the astro exposure with the planned total underneath (#224). */
@Composable
internal fun AstroTimerOverlay(elapsedMs: Long, totalMs: Long, modifier: Modifier = Modifier) {
    val elapsed = formatElapsed(elapsedMs)
    val total = formatElapsed(totalMs)
    val totalText = stringResource(R.string.astro_timer_total, total)
    Column(
        modifier = modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = if (totalMs > 0) "$elapsed $totalText" else elapsed
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = elapsed,
            style = MaterialTheme.typography.displayMedium.copy(
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.Medium,
            ),
            color = Color.White,
            modifier = Modifier
                .background(CameraChromeColors.overlayContainer, RoundedCornerShape(18.dp))
                .padding(horizontal = CameraSpacing.Lg, vertical = CameraSpacing.Sm),
        )
        if (totalMs > 0) {
            Text(
                totalText,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.padding(top = CameraSpacing.Xs),
            )
        }
    }
}

/** Hint pill above the shutter, in the zoom pill's place (#224): shake warning or the waiting advice. */
@Composable
internal fun AstroNoticePill(notice: AstroNotice, modifier: Modifier = Modifier) {
    val colors = CameraChromeColors
    Surface(
        shape = CircleShape,
        color = colors.overlayContainer,
        modifier = modifier.testTag("ASTRO_NOTICE"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (notice == AstroNotice.SHAKE) {
                Icon(painterResource(R.drawable.ic_astro_shake), contentDescription = null, tint = Color.Unspecified, modifier = Modifier.size(22.dp))
            }
            Text(
                stringResource(if (notice == AstroNotice.SHAKE) R.string.astro_shake_hint else R.string.astro_wait_longer),
                style = MaterialTheme.typography.labelLarge,
                color = colors.primaryGlyph,
                maxLines = 1,
            )
        }
    }
}

/** Real progress ring around the shutter while the astro exposure runs; never an endless spinner. */
@Composable
internal fun AstroCaptureRing(progress: Float) {
    val shown by animateFloatAsState(progress.coerceIn(0f, 1f), tween(250), label = "astroRing")
    CircularProgressIndicator(
        progress = { shown },
        modifier = Modifier.size(ShutterButtonDefaults.OuterRingDiameter),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = 4.dp,
    )
}

/** Soft black veil after the first astro frame; a tap anywhere wakes the screen without stopping the capture. */
@Composable
internal fun AstroDimOverlay(dimmed: Boolean, onWake: () -> Unit) {
    val alpha by animateFloatAsState(if (dimmed) ASTRO_DIM_ALPHA else 0f, tween(600), label = "astroDim")
    if (!dimmed && alpha == 0f) return
    val description = stringResource(R.string.astro_dimmed)
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
            .background(Color.Black)
            .then(if (dimmed) Modifier.pointerInput(Unit) { detectTapGestures { onWake() } } else Modifier)
            .semantics { contentDescription = description },
    )
}

private const val ASTRO_DIM_ALPHA = 0.72f
