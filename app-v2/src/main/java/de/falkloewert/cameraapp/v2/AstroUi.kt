package de.falkloewert.cameraapp.v2

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.ui.R as CoreUiR
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonDefaults
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.RobotoFlexFontFamily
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
        shape = MaterialTheme.shapes.large,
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

/**
 * The 3 s countdown before the astro exposure starts (#224): a huge bright number without a container. Each second
 * pops in small and grows into place while the previous one fades out quickly and grows a little. Both numbers are
 * plain children of one fixed 360-dp box, centered and scaled around their own center, so nothing can slip to the
 * edge or be cut off by a layout transform.
 */
@Composable
internal fun AstroCountdownOverlay(seconds: Int, glyphAngle: State<Float>, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.astro_countdown_description, seconds, seconds)
    var current by remember { mutableIntStateOf(seconds) }
    var previous by remember { mutableStateOf<Int?>(null) }
    var epoch by remember { mutableIntStateOf(0) }
    LaunchedEffect(seconds) {
        if (seconds != current) {
            previous = current
            current = seconds
            epoch++
        }
    }
    val enter = remember(epoch) { Animatable(0f) }
    val exit = remember(epoch) { Animatable(0f) }
    LaunchedEffect(epoch) {
        enter.snapTo(0f)
        exit.snapTo(0f)
        if (previous != null) {
            exit.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
            previous = null
        }
        enter.animateTo(1f, tween(360, easing = FastOutSlowInEasing))
    }
    Box(
        modifier = modifier.size(360.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = description
        },
        contentAlignment = Alignment.Center,
    ) {
        previous?.let { value ->
            val p = exit.value
            val alpha = (1f - p).coerceIn(0f, 1f)
            val scale = 1f + 0.4f * p
            CountdownNumber(value, alpha, scale, glyphAngle)
        }
        val p = enter.value
        CountdownNumber(current, (p / 0.35f).coerceIn(0f, 1f), 0.38f + 0.62f * p, glyphAngle)
    }
}

@Composable
private fun CountdownNumber(value: Int, alpha: Float, scale: Float, glyphAngle: State<Float>) {
    Text(
        text = "$value",
        style = ASTRO_COUNTDOWN_TEXT,
        color = CameraChromeColors.primaryGlyph,
        modifier = Modifier
            .clearAndSetSemantics {}
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
                rotationZ = glyphAngle.value
            },
    )
}

private val ASTRO_COUNTDOWN_TEXT = TextStyle(
    fontFamily = RobotoFlexFontFamily,
    fontSize = 224.sp,
    lineHeight = 228.sp,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = "tnum",
)

/** Roboto Flex in Light: the app's family starts at Normal and would draw the big timer heavier. */
@OptIn(ExperimentalTextApi::class)
private val ASTRO_TIMER_FONT = FontFamily(
    Font(
        CoreUiR.font.roboto_flex,
        FontWeight.Light,
        variationSettings = FontVariation.Settings(FontVariation.weight(FontWeight.Light.weight)),
    ),
)

private val ASTRO_TIMER_TEXT = TextStyle(
    fontFamily = ASTRO_TIMER_FONT,
    fontWeight = FontWeight.Light,
    fontFeatureSettings = "tnum",
)

private val ASTRO_TIMER_SIZE = 176.dp

/** `3:59` is 1.97 times as wide as its font size in Roboto Flex Light (tabular digits), plus a hair of margin. */
private const val ASTRO_TIMER_WIDTH_EM = 2f

/** Size of the big timer: in dp, so a large system font cannot push it past a viewfinder [width] wide. */
internal fun astroTimerSize(width: Dp): Dp = minOf(ASTRO_TIMER_SIZE, width / ASTRO_TIMER_WIDTH_EM)

/**
 * Large remaining timer of the astro exposure (#224): counts down from the planned total to `0:00`, without a
 * container, in the size of the reference screenshot. TalkBack reads the
 * time left in words when asked; no live region, it would talk every second for up to four minutes.
 */
@Composable
internal fun AstroTimerOverlay(elapsedMs: Long, totalMs: Long, modifier: Modifier = Modifier) {
    val remaining = formatAstroRemaining(elapsedMs, totalMs)
    val description = astroRemainingDescription(astroRemainingSeconds(elapsedMs, totalMs))
    BoxWithConstraints(
        modifier = modifier.semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        val size = with(LocalDensity.current) { astroTimerSize(maxWidth).toSp() }
        Text(
            text = remaining,
            style = ASTRO_TIMER_TEXT.copy(fontSize = size, lineHeight = size),
            color = Color.White.copy(alpha = 0.82f),
            modifier = Modifier.clearAndSetSemantics {},
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** „Noch 3 Minuten 59 Sekunden“; a part that is zero is left out. */
@Composable
private fun astroRemainingDescription(seconds: Int): String {
    val minutes = seconds / 60
    val rest = seconds % 60
    val parts = listOfNotNull(
        if (minutes > 0) pluralStringResource(R.plurals.astro_remaining_minutes, minutes, minutes) else null,
        if (rest > 0 || minutes == 0) pluralStringResource(R.plurals.astro_remaining_seconds, rest, rest) else null,
    )
    return stringResource(R.string.astro_remaining, parts.joinToString(" "))
}

/**
 * Hint above the shutter, in the zoom pill's place (#224): the shake warning in its dark pill with the red-white
 * icon, or one rotating tip as plain white text without a background box. Tips are picked from weighted pools
 * (time stages, rare easter eggs) and enter with a category-specific motion; the caller fades them slowly.
 */
@Composable
internal fun AstroNoticePill(
    notice: AstroNotice,
    totalMs: Long,
    picker: AstroTipPicker,
    modifier: Modifier = Modifier,
) {
    val colors = CameraChromeColors
    if (notice != AstroNotice.SHAKE) {
        val info = stringArrayResource(R.array.astro_tips_info)
        val atmosphere = stringArrayResource(R.array.astro_tips_atmosphere)
        val humor = stringArrayResource(R.array.astro_tips_humor)
        val fact = stringArrayResource(R.array.astro_tips_fact)
        val timeStart = stringArrayResource(R.array.astro_tips_time_start)
        val timeMid = stringArrayResource(R.array.astro_tips_time_mid)
        val timeEnd = stringArrayResource(R.array.astro_tips_time_end)
        val egg = stringArrayResource(R.array.astro_tips_egg)
        val counts = AstroTipCounts(
            info = info.size,
            atmosphere = atmosphere.size,
            humor = humor.size,
            fact = fact.size,
            timeStart = timeStart.size,
            timeMid = timeMid.size,
            timeEnd = timeEnd.size,
            egg = egg.size,
        )
        val tip = picker.tipForSlot((notice as AstroNotice.Tip).slot, totalMs, counts) ?: return
        val text = when (tip.category) {
            AstroTipCategory.INFO -> info
            AstroTipCategory.ATMOSPHERE -> atmosphere
            AstroTipCategory.HUMOR -> humor
            AstroTipCategory.FACT -> fact
            AstroTipCategory.TIME_START -> timeStart
            AstroTipCategory.TIME_MID -> timeMid
            AstroTipCategory.TIME_END -> timeEnd
            AstroTipCategory.EGG -> egg
        }.getOrElse(tip.index) { "" }
        AstroTipText(text, tip.category, modifier.testTag("ASTRO_NOTICE"))
        return
    }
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
            Icon(painterResource(R.drawable.ic_astro_shake), contentDescription = null, tint = Color.Unspecified, modifier = Modifier.size(22.dp))
            Text(
                stringResource(R.string.astro_shake_hint),
                style = MaterialTheme.typography.labelLarge,
                color = colors.primaryGlyph,
                maxLines = 1,
            )
        }
    }
}

/** One tip as plain white text with a soft shadow, entering with a motion that fits its category. */
@Composable
private fun AstroTipText(text: String, category: AstroTipCategory, modifier: Modifier = Modifier) {
    val progress = remember(category, text) { Animatable(0f) }
    LaunchedEffect(category, text) {
        progress.animateTo(
            1f,
            when (category) {
                AstroTipCategory.ATMOSPHERE -> tween(1_100, easing = FastOutSlowInEasing)
                AstroTipCategory.HUMOR -> spring(dampingRatio = 0.45f, stiffness = 260f)
                AstroTipCategory.EGG -> tween(720, easing = FastOutSlowInEasing)
                else -> tween(650, easing = FastOutSlowInEasing)
            },
        )
    }
    val v = progress.value
    val density = LocalDensity.current
    val d6 = with(density) { 6.dp.toPx() }
    val d10 = with(density) { 10.dp.toPx() }
    val d14 = with(density) { 14.dp.toPx() }
    val d18 = with(density) { 18.dp.toPx() }
    val tx: Float
    val ty: Float
    val scale: Float
    val rotation: Float
    when (category) {
        AstroTipCategory.INFO -> { tx = 0f; ty = (1f - v) * d10; scale = 1f; rotation = 0f }
        AstroTipCategory.ATMOSPHERE -> { tx = 0f; ty = (1f - v) * d6; scale = 0.94f + 0.06f * v; rotation = 0f }
        AstroTipCategory.HUMOR -> { tx = 0f; ty = 0f; scale = 0.85f + 0.15f * v; rotation = (1f - v) * -2f }
        AstroTipCategory.FACT -> { tx = (1f - v) * d18; ty = 0f; scale = 1f; rotation = 0f }
        AstroTipCategory.TIME_START -> { tx = 0f; ty = (1f - v) * d14; scale = 1f; rotation = 0f }
        AstroTipCategory.TIME_MID -> { tx = 0f; ty = 0f; scale = 0.90f + 0.10f * v; rotation = 0f }
        AstroTipCategory.TIME_END -> { tx = 0f; ty = (1f - v) * d14; scale = 0.96f + 0.04f * v; rotation = 0f }
        AstroTipCategory.EGG -> { tx = (1f - v) * d10; ty = 0f; scale = 0.70f + 0.30f * v; rotation = (1f - v) * -5f }
    }
    Text(
        text = astroTipAnnotated(text),
        style = MaterialTheme.typography.titleMedium.copy(
            lineHeight = 22.sp,
            shadow = Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset.Zero, blurRadius = 8f),
        ),
        color = Color.White.copy(alpha = 0.92f),
        maxLines = 3,
        softWrap = true,
        textAlign = TextAlign.Center,
        modifier = modifier.widthIn(max = 330.dp).graphicsLayer {
            translationX = tx
            translationY = ty
            scaleX = scale
            scaleY = scale
            rotationZ = rotation
        },
    )
}

/** Turns the `**bold**` markers of the tip resources into styled spans, leaving line breaks intact. */
internal fun astroTipAnnotated(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val start = text.indexOf("**", i)
        if (start < 0) {
            append(text.substring(i))
            break
        }
        if (start > i) append(text.substring(i, start))
        val end = text.indexOf("**", start + 2)
        if (end < 0) {
            append(text.substring(start))
            break
        }
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
            append(text.substring(start + 2, end))
        }
        i = end + 2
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
