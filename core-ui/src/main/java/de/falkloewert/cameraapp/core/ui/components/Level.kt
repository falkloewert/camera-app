package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import de.falkloewert.cameraapp.core.ui.rotation.RotationPolicy
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** An axis of the level snaps at 1 degree and lets go above 2.5 (DESIGN-SYSTEM 6.2). */
fun levelled(off: Double, before: Boolean) = abs(off) <= if (before) 2.5 else 1.0

/** Looking so steeply up or down that a horizon means nothing. Lets go later than it starts, so it doesn't flicker. */
fun overhead(pitch: Double, before: Boolean) = abs(pitch) > if (before) 62 else 68

/**
 * How the phone is held, for [Level]. Angles in degrees, turns clockwise on the screen.
 *
 * [quarter] is the way it is held (upright, on its side), [roll] what is missing to level from there. [pitch] is
 * negative when the camera looks down. [steep] shows the cross instead of the line; [drift] is how far it then is from
 * straight down or up, as a screen direction whose length is the sine of the angle.
 */
data class LevelReading(
    val quarter: Float,
    val roll: Float,
    val pitch: Float,
    val steep: Boolean,
    val drift: Offset,
    val rollLevel: Boolean,
    val pitchLevel: Boolean,
    val plumb: Boolean,
    /** The number beside the line; null once the phone is turned too far for it to mean anything. */
    val degrees: Int?,
)

/** Turns the direction of gravity into [LevelReading]s. Keeps the last one, everything that snaps has a hysteresis. */
class LevelSense {
    private var last: LevelReading? = null

    /**
     * [x], [y], [z] point up, seen from the phone: to its right edge, its top edge and out of its screen, length 1.
     * [display] is the window's `Surface.ROTATION_*`. The front preview is a mirror, so its horizon lies the same way.
     */
    fun read(x: Float, y: Float, z: Float, front: Boolean, display: Int = 0): LevelReading {
        val before = last
        val lying = hypot(x, y)
        val turn = degrees(atan2(x, y)) - 90f * display
        // Almost flat on the table gravity no longer tells how the phone is held.
        val quarter = if (before != null && lying < FLAT) before.quarter else RotationPolicy.snapToCardinal(turn, before?.quarter)
        val roll = RotationPolicy.shortestAngleDelta(quarter, turn)
        val pitch = degrees(atan2(if (front) z else -z, lying))
        val steep = overhead(pitch.toDouble(), before?.steep == true)
        val rollLevel = !steep && levelled(roll.toDouble(), before?.rollLevel == true)
        val side = (if (pitch < 0) lying else -lying).let { Offset(it * sin(radians(turn)), -it * cos(radians(turn))) }
        val reading = LevelReading(
            quarter = quarter,
            roll = roll,
            pitch = pitch,
            steep = steep,
            drift = side,
            rollLevel = rollLevel,
            pitchLevel = !steep && levelled(pitch.toDouble(), before?.pitchLevel == true),
            plumb = steep && levelled(degrees(asin(lying.coerceAtMost(1f))).toDouble(), before?.plumb == true),
            degrees = when {
                steep || abs(roll) > NUMBER_MAX -> null
                rollLevel -> 0
                else -> before?.degrees?.takeIf { abs(roll - it) < NUMBER_STEP } ?: roll.roundToInt()
            },
        )
        // The noise of a sensor at rest is no news: the same reading again, so a phone that stands still draws nothing.
        return if (before != null && reading.sameAs(before)) before else reading.also { last = it }
    }

    private fun LevelReading.sameAs(other: LevelReading) =
        abs(pitch - other.pitch) < NOISE && (steep || abs(roll - other.roll) < NOISE) &&
            (drift - other.drift).getDistance() < radians(NOISE) &&
            copy(roll = other.roll, pitch = other.pitch, drift = other.drift) == other

    private companion object {
        const val FLAT = 0.35f
        /** Degrees. Too little to see. */
        const val NOISE = 0.1f
        const val NUMBER_MAX = 45f
        /** The number only changes when it is clearly another one. */
        const val NUMBER_STEP = 0.6f
    }
}

private fun degrees(radians: Float) = radians * 180f / PI.toFloat()
private fun radians(degrees: Float) = degrees * PI.toFloat() / 180f

/** Between the line (0) and the cross (1). Kept by the caller, so a level that comes back begins with the last shape. */
@Composable
fun rememberLevelMorph(): Animatable<Float, AnimationVector1D> = remember { Animatable(0f) }

/**
 * The level of the viewfinder. Held upright: a fixed line with a mark in the middle, the horizon turning over it and a
 * shorter line that moves up and down with the pitch. Each turns yellow once it is straight, the fixed line when both
 * are. Looking steeply up or down the lines shrink into a fixed white cross in a circle and a yellow one that moves
 * to where the camera leans. [onSnap] is called when something snaps while the level is there, not when it appears.
 */
@Composable
fun Level(
    reading: LevelReading,
    morph: Animatable<Float, AnimationVector1D>,
    modifier: Modifier = Modifier,
    onSnap: () -> Unit = {},
) {
    val snap by rememberUpdatedState(onSnap)
    var seen by remember { mutableStateOf(reading) }
    LaunchedEffect(reading.rollLevel, reading.pitchLevel, reading.plumb) {
        val before = seen
        seen = reading
        if (reading.rollLevel && !before.rollLevel || reading.pitchLevel && !before.pitchLevel || reading.plumb && !before.plumb) snap()
    }
    LaunchedEffect(reading.steep) { morph.animateTo(if (reading.steep) 1f else 0f, tween(MORPH_MS)) }

    // The shortest way round, not back through all quarters.
    var held by remember { mutableFloatStateOf(reading.quarter) }
    val next = RotationPolicy.nextContinuousRotation(held, reading.quarter)
    if (next != held) held = next
    val quarter = glide(held)
    val roll = glide(if (reading.steep || reading.rollLevel) 0f else reading.roll)
    val pitch = glide(if (reading.pitchLevel) 0f else reading.pitch.coerceIn(-PITCH_MAX, PITCH_MAX))
    val drift = when {
        !reading.steep || reading.plumb -> Offset.Zero
        else -> reading.drift / sin(radians(BOWL_DEGREES))
    }.let { if (it.getDistance() > 1f) it / it.getDistance() else it }
    val driftX = glide(drift.x)
    val driftY = glide(drift.y)
    val fixedColor = signal(reading.rollLevel && reading.pitchLevel, "fixed")
    val rollColor = signal(reading.rollLevel || reading.steep, "roll")
    val pitchColor = signal(reading.pitchLevel, "pitch")

    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(
        fontFeatureSettings = "tnum",
        shadow = Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 4f),
    )
    // Keeps its last value while it fades out with the lines.
    var number by remember { mutableStateOf(reading.degrees ?: 0) }
    if (reading.degrees != null) number = reading.degrees
    val numberAlpha = animateFloatAsState(if (reading.degrees != null) 1f else 0f, tween(MORPH_MS), label = "number")
    val text = remember(number, style, measurer) { measurer.measure("$number°", style) }

    Canvas(modifier) {
        val steep = morph.value
        val upright = 1f - steep
        val gap = (GAP * upright).toPx()
        val end = lerp(LINE, ARM, steep).toPx()
        val arm = ARM.toPx()

        if (steep > 0f) {
            val radius = BOWL.toPx() * (0.6f + 0.4f * steep)
            drawCircle(Color.Black.copy(alpha = 0.35f * steep), radius, style = Stroke(2.5.dp.toPx()))
            drawCircle(Color.White.copy(alpha = 0.6f * steep), radius, style = Stroke(1.dp.toPx()))
        }
        rotate(quarter.value) {
            val color = fixedColor.value
            pair(gap, end, color)
            line(center - Offset(0f, arm), center + Offset(0f, arm), color)
            if (upright > 0f) {
                val faded = color.copy(alpha = color.alpha * upright)
                // The ends stick out beside the horizon.
                pair(end, end + TICK.toPx(), faded)
                val height = pitch.value.dp.toPx()
                withTransform({ translate(0f, height * upright) }) {
                    pair(gap, lerp(PITCH_LINE, ARM, steep).toPx(), pitchColor.value.let { it.copy(alpha = it.alpha * upright) })
                }
                drawText(
                    text,
                    color = rollColor.value,
                    // Beyond the fixed line, where neither of the moving ones gets.
                    topLeft = center + Offset((LINE + TICK + 6.dp).toPx(), -text.size.height / 2f),
                    alpha = numberAlpha.value * upright,
                )
            }
        }
        val reach = BOWL.toPx() * steep
        withTransform({
            translate(driftX.value * reach, driftY.value * reach)
            rotate(quarter.value + roll.value * upright, center)
        }) {
            pair(gap, end, rollColor.value)
            // The upright of the cross grows out of the line.
            if (steep > 0f) line(center - Offset(0f, arm * steep), center + Offset(0f, arm * steep), rollColor.value)
        }
    }
}

/** The same stroke on both sides of the middle. */
private fun DrawScope.pair(from: Float, to: Float, color: Color) {
    for (side in listOf(-1f, 1f)) line(center + Offset(side * from, 0f), center + Offset(side * to, 0f), color)
}

/** With a dark edge, to be seen on sky and snow. */
private fun DrawScope.line(from: Offset, to: Offset, color: Color) {
    drawLine(Color.Black.copy(alpha = 0.35f * color.alpha), from, to, (STROKE + 1.5.dp).toPx(), StrokeCap.Round)
    drawLine(color, from, to, STROKE.toPx(), StrokeCap.Round)
}

/** Quick enough to feel attached, slow enough to hide the steps of the sensor. No overshoot. */
@Composable
private fun glide(target: Float) = animateFloatAsState(target, spring(dampingRatio = 1f, stiffness = 600f), label = "glide")

@Composable
private fun signal(reached: Boolean, label: String) =
    animateColorAsState(if (reached) CameraChromeColors.levelerFocusSignal else Color.White.copy(alpha = 0.65f), tween(180), label = label)

private const val MORPH_MS = 350
private val STROKE = 1.4.dp
private val GAP = 4.dp
private val LINE = 80.dp
private val TICK = 10.dp
private val ARM = 6.dp

/** The pitch line moves 1 dp for each degree, up to here. */
private val PITCH_LINE = 48.dp
private const val PITCH_MAX = 30f

/** The edge of the circle is this far from straight down. */
private val BOWL = 34.dp
private const val BOWL_DEGREES = 20f
