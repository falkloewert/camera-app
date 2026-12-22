package de.falkloewert.cameraapp.feature.panorama

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.*
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.PanoramaCamera
import de.falkloewert.cameraapp.core.camera.capability.*
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.ui.components.ShutterButton
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.components.ZoomChip
import de.falkloewert.cameraapp.core.ui.components.ZoomPill
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import kotlin.math.*
import kotlinx.coroutines.*

@Composable
fun PanoramaScreen(
    sphere: Boolean,
    capabilities: CameraCapabilities,
    initialFacing: LensFacing,
    media: MediaConfig,
    onClose: () -> Unit,
    shutterBottom: Dp,
    switchButton: @Composable (() -> Unit) -> Unit,
    thumbnail: @Composable () -> Unit,
    chrome: @Composable BoxScope.(busy: Boolean, lens: CameraCapability) -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val preview = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    var facing by remember { mutableStateOf(initialFacing) }
    val lens = checkNotNull(capabilities.forFacing(facing))
    val other = if (facing == LensFacing.BACK) LensFacing.FRONT else LensFacing.BACK
    val front = facing == LensFacing.FRONT
    var zoom by remember(facing) { mutableFloatStateOf(1f) }
    var viewing by remember { mutableStateOf<Uri?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let { uri -> viewing = uri } }
    var camera by remember { mutableStateOf<PanoramaCamera?>(null) }
    var attitude by remember { mutableStateOf<Attitude?>(null) }
    var compass by remember { mutableStateOf<Attitude?>(null) }
    var held by remember { mutableIntStateOf(0) }
    var series by remember { mutableStateOf<Series?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var started by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val active = series
    val work by PanoramaQueue.work.collectAsStateWithLifecycle()
    // Asked when the first panorama goes to the background. It runs with or without.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val busy = active != null
    val uri = viewing
    if (uri != null) {
        BackHandler { viewing = null }
        SphereViewer(uri) { viewing = null }
        return
    }

    LifecycleStartEffect(Unit) {
        started = true
        val sensors = context.getSystemService(SensorManager::class.java)
        // Guidance follows the gyroscope alone: next to a fridge the compass would shift all targets mid-series.
        val north = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val motion = sensors?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: north
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                val matrix = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                val now = Attitude(matrix, event.timestamp)
                if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) compass = now
                if (event.sensor.type == motion?.type) {
                    held = now.rotation(held)
                    attitude = now
                }
            }
        }
        if (north != null && north != motion) sensors.registerListener(listener, north, SensorManager.SENSOR_DELAY_UI)
        if (motion == null || !sensors.registerListener(listener, motion, SensorManager.SENSOR_DELAY_GAME)) {
            message = R.string.sensor_failed
        }
        onStopOrDispose {
            sensors?.unregisterListener(listener)
            started = false
            attitude = null
            task?.cancel()
        }
    }
    LaunchedEffect(started, facing, zoom, retry) {
        if (!started) return@LaunchedEffect
        try {
            val session = PanoramaCamera.open(context, owner, preview.surfaceProvider, facing, zoom)
            camera = session
            try { awaitCancellation() } finally {
                camera = null
                session.close()
            }
        } catch (e: Exception) {
            ensureActive()
            Log.w("Panorama", "Cannot bind photo session", e)
            message = R.string.camera_failed
        }
    }
    DisposableEffect(busy) {
        preview.keepScreenOn = busy
        onDispose { preview.keepScreenOn = false }
    }
    BackHandler { if (busy) task?.cancel() else onClose() }
    val canSwitch = !busy && !sphere && capabilities.forFacing(other)?.shortTangent != null
    fun switchLens() {
        facing = other
        message = null
    }

    val sample = attitude
    val display = preview.display?.rotation ?: 0
    val naturalLandscape = (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) != (display % 2 == 1)
    val rotation = active?.plan?.rotation ?: held
    val pose = sample?.pose(rotation, front)
    val horizontal = (rotation % 2 == 0) != naturalLandscape
    val vertical = !sphere && !horizontal
    val limit = startLimit(vertical)
    val steep = pose != null && abs(pose.pitch) > limit
    val flat = pose != null && abs(pose.pitch) > 65
    val ready = pose != null && !steep && (vertical && flat || abs(pose.roll) < 25)
    val aims = pose?.let { now -> active?.let { it.goals.map { goal -> goal to it.plan.error(now, goal.pose) } } }.orEmpty()
    val errors = aims.map { it.second }
    val aim = aims.minByOrNull { (_, way) -> hypot(way.right, way.up) }
    val error = aim?.second
    val sense = remember(rotation, front) { RollSense() }
    val turned = remember(sample, sense) { if (sample == null || pose == null) 0.0 else sense.roll(pose, sample.facing(rotation, front)) }
    val roll = error?.roll ?: turned
    // How far to tilt back or forth: to the next target. Before the start to the horizon, or straight up or down.
    val rest = if (pose == null || abs(pose.pitch) < 45) 0.0 else 90 * sign(pose.pitch)
    val tilt = when {
        pose == null -> 0.0
        vertical && error != null -> error.up
        else -> (aim?.first?.pose?.pitch ?: rest) - pose.pitch
    }
    var onLevel by remember { mutableStateOf(false) }
    var onTilt by remember { mutableStateOf(false) }
    var over by remember { mutableStateOf(false) }
    SideEffect {
        over = pose != null && overhead(pose.pitch, over)
        onLevel = pose != null && levelled(roll, onLevel)
        onTilt = pose != null && levelled(tilt, onTilt)
    }
    // During a series a vibration means that a photo was taken, nothing else.
    LaunchedEffect(onLevel) {
        if (onLevel && !over && series == null) preview.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
    LaunchedEffect(over && onTilt) {
        if (over && onTilt && series == null) preview.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
    val hint = when {
        message != null -> stringResource(checkNotNull(message))
        active != null -> progress(active) + "  " +
            stringResource(when {
                active.capturing -> R.string.hold
                error == null -> R.string.waiting
                hypot(error.right, error.up) < 12 && abs(error.roll) > 5 -> R.string.straight
                error.centered -> R.string.hold
                active.count == 1 && errors.size > 1 -> if (horizontal) R.string.choose_side else R.string.choose_height
                else -> R.string.aim
            })
        camera == null || pose == null -> stringResource(R.string.waiting)
        steep && !vertical -> stringResource(when {
            pose.pitch < 0 -> R.string.higher
            sphere -> R.string.lower
            else -> R.string.lower_flat
        })
        !ready -> stringResource(R.string.straight)
        sphere -> stringResource(R.string.sphere)
        horizontal -> stringResource(R.string.horizontal)
        else -> stringResource(R.string.vertical)
    }
    LaunchedEffect(message) {
        if (message == R.string.pano_queued || message == R.string.series_failed || message == R.string.discarded) {
            delay(3500)
            message = null
        }
    }
    fun shutter() {
        if (active != null) { active.finish(); return }
        val session = camera ?: return
        if (!ready || series != null) return
        message = null
        val now = attitude ?: return
        val facing = now.facing(rotation, front)
        val north = compass?.let { wrap(it.facing(rotation, front) - facing) } ?: 0.0
        val plan = planSweep(sphere, rotation, naturalLandscape, Pose(facing, pose.pitch), checkNotNull(lens.shortTangent), zoom)
        val next = Series(plan, front)
        series = next
        task = scope.launch {
            try {
                next.record(context, session, media, north, { attitude }) {
                    preview.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
                PanoramaQueue.resume(context)
                message = R.string.pano_queued
                if (Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (e: Exception) {
                if (!isActive) message = R.string.discarded else {
                    Log.w("Panorama", "Series failed", e)
                    message = R.string.series_failed
                }
            } finally {
                series = null
                task = null
            }
        }
    }

    val flip by rememberUpdatedState { if (canSwitch) switchLens() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onDoubleTap = { flip() }) }.padding(bottom = shutterBottom + 100.dp).statusBarsPadding(), contentAlignment = Alignment.Center) {
            AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
            if (pose != null) {
                Guide(
                    aims = aims.associate { (goal, way) -> goal.before to way }, aiming = active != null, roll = roll, tilt = tilt,
                    // Before the start the number is the plain tilt of the camera, in a series what is left to go.
                    shown = if (active != null) tilt else if (onTilt) rest else pose.pitch,
                    plumb = if (over) pose.plumb() else null, levelled = onLevel, tilted = onTilt, capturing = active?.capturing == true,
                    angle = (rotation - display) * 90f, mirrored = front,
                )
            }
            Column(
                Modifier.align(Alignment.TopCenter)
                    .padding(horizontal = 64.dp, vertical = 18.dp)
                    .background(Color.Black.copy(alpha = 0.72f), MaterialTheme.shapes.large)
                    .padding(horizontal = 14.dp, vertical = 10.dp).testTag("GUIDE"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(hint, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                if (message == R.string.camera_failed) {
                    TextButton(onClick = { message = null; retry++ }) { Text(stringResource(R.string.retry)) }
                }
                if (active != null) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { active.fraction })
                } else if (work.stuck > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.pano_stuck), color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { PanoramaQueue.discardStuck(context) }) { Text(stringResource(R.string.pano_discard)) }
                        TextButton(onClick = { PanoramaQueue.retryStuck(context) }) { Text(stringResource(R.string.pano_again)) }
                    }
                }
            }
        }
        val wide = lens.zoomRange.min
        AnimatedVisibility(
            visible = !busy && wide < 0.95f && validOptics(checkNotNull(lens.shortTangent), wide),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = shutterBottom + CameraUiMetrics.ShutterTouchTargetSize + CameraUiMetrics.ZoomPillGap),
            enter = fadeIn(tween(250)), exit = fadeOut(tween(250)),
        ) {
            ZoomPill(
                listOf(wide, 1f).map { ZoomChip(it, active = it == zoom) },
                onZoom = { if (!busy) { zoom = it; message = null } },
                Modifier.testTag("PANO_LENS"),
            )
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = shutterBottom, start = 28.dp, end = 28.dp)) {
            Box(Modifier.align(Alignment.CenterStart)) {
                if (busy) {
                    TextButton(onClick = { task?.cancel() }, modifier = Modifier.testTag("PANO_CANCEL")) { Text(stringResource(R.string.cancel)) }
                } else {
                    thumbnail()
                }
            }
            ShutterButton(
                state = if (busy) ShutterButtonState.PhotoStop else ShutterButtonState.PhotoIdle,
                enabled = active?.canFinish ?: (camera != null && ready),
                contentDescription = stringResource(if (busy) R.string.finish else R.string.start),
                onClick = ::shutter, modifier = Modifier.align(Alignment.Center),
            )
            Box(Modifier.align(Alignment.CenterEnd)) {
                if (canSwitch) {
                    switchButton(::switchLens)
                } else if (sphere && !busy) {
                    TextButton(onClick = { open.launch("image/*") }, modifier = Modifier.testTag("SPHERE_VIEWER")) {
                        Text(stringResource(R.string.open))
                    }
                }
            }
        }
        chrome(busy, lens)
    }
}

/** Degrees for a sweep, whose number of photos depends on the distance. A sphere has a fixed number. */
@Composable
private fun progress(series: Series) = when {
    series.plan.projection == Projection.SPHERE -> stringResource(R.string.targets, series.count, series.plan.sphere.size)
    else -> stringResource(R.string.covered, (series.fraction * series.plan.total).roundToInt(), series.plan.total.roundToInt())
}

/** Guide scale: this far apart on the screen is one degree. A target counts as hit when its dot is inside the ring. */
private val DEGREE = 5.dp
private val RING = 28.dp
private val DOT = 8.dp
private val REACH = 150.dp

/** Looking straight down before the start: the ring, its edge this many degrees away. */
private val BOWL = 34.dp
private const val BOWL_DEGREES = 20.0

/** Quick enough to feel attached, slow enough to hide the steps of the sensor. No overshoot. */
private val GLIDE = spring<Float>(dampingRatio = 1f, stiffness = 600f)

private fun lerp(from: Float, to: Float, part: Float) = from + (to - from) * part

@Composable
private fun glide(target: Float) = animateFloatAsState(target, GLIDE, label = "glide")

@Composable
private fun fade(shown: Boolean, full: Float = 1f) = animateFloatAsState(if (shown) full else 0f, tween(220), label = "fade")

@Composable
private fun signal(reached: Boolean) =
    animateColorAsState(if (reached) CameraChromeColors.levelerFocusSignal else Color.White, tween(180), label = "signal")

/** One of the two places for the next photo. It keeps its last place while it fades. */
private class Dot(val x: State<Float>, val y: State<Float>, val alpha: State<Float>, val color: State<Color>)

@Composable
private fun dot(way: TargetError?, near: Boolean, capturing: Boolean, mirrored: Boolean): Dot {
    // Begins in the ring: a new target slides out of the photo just taken.
    var last by remember { mutableStateOf(Offset.Zero) }
    if (way != null) {
        val offset = Offset((if (mirrored) -way.right else way.right).toFloat(), -way.up.toFloat()) * DEGREE.value
        val length = offset.getDistance()
        last = if (length > REACH.value) offset * (REACH.value / length) else offset
    }
    val alpha = when {
        way == null || capturing -> 0f
        near -> 1f
        else -> 0.4f
    }
    return Dot(glide(last.x), glide(last.y), animateFloatAsState(alpha, tween(220), label = "dot"), signal(way?.centered == true))
}

/**
 * One line for both ways to hold the phone wrong: it turns with the [roll] and moves up and down with the [tilt],
 * until it lies between the two fixed marks. During a series it runs through the next target. Before, it stays in the
 * middle at any slant between level and straight up or down, there only its turn matters. The numbers say the same.
 * Looking steeply up or down there is no horizon: the line shrinks to a cross, which moves into the ring with
 * [plumb], the way to straight up or down, and still turns with the roll. During a series it sits on the next target.
 * All of it turns with the device, not with the screen. [aims] are keyed by [Goal.before].
 */
@Composable
private fun Guide(
    aims: Map<Boolean, TargetError>,
    aiming: Boolean,
    roll: Double,
    tilt: Double,
    shown: Double,
    plumb: TargetError?,
    levelled: Boolean,
    tilted: Boolean,
    capturing: Boolean,
    angle: Float,
    mirrored: Boolean,
) {
    val nearest = aims.values.minOfOrNull { hypot(it.right, it.up) } ?: 0.0
    val dots = listOf(true, false).map { before ->
        key(before) {
            val way = aims[before]
            dot(way, way != null && hypot(way.right, way.up) < nearest + 8, capturing, mirrored)
        }
    }
    val hit = aims.values.any { it.centered }
    // The shortest way round, not back through all quarters.
    var quarter by remember { mutableFloatStateOf(angle) }
    if (wrap((angle - quarter).toDouble()) != 0.0) quarter += wrap((angle - quarter).toDouble()).toFloat()
    val device = glide(quarter)
    // The roll belongs to the unmirrored photo, the horizon on the front preview tilts the other way.
    val turn = glide(if (levelled) 0f else (if (mirrored) roll else -roll).toFloat())
    val way = when {
        tilted -> 0.0
        aiming -> (-tilt * DEGREE.value).coerceIn(-REACH.value.toDouble(), REACH.value.toDouble())
        else -> -tilt * DEGREE.value * (1 - ((abs(tilt) - 10) / 15).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) })
    }
    val height = glide(way.toFloat())
    val cross = animateFloatAsState(if (plumb != null) 1f else 0f, tween(350), label = "cross")
    val target = if (aiming) aims.values.minByOrNull { hypot(it.right, it.up) } else plumb
    var spot by remember { mutableStateOf(Offset.Zero) }
    if (target != null) {
        val scale = if (aiming) DEGREE.value else (BOWL.value / BOWL_DEGREES).toFloat()
        val reach = if (aiming) REACH.value else BOWL.value
        val offset = Offset((if (mirrored) -target.right else target.right).toFloat(), -target.up.toFloat()) * scale
        val length = offset.getDistance()
        spot = when {
            !aiming && tilted -> Offset.Zero
            length > reach -> offset * (reach / length)
            else -> offset
        }
    }
    val spotX = glide(spot.x)
    val spotY = glide(spot.y)
    val aimed = fade(!aiming || target != null && !capturing)
    // Before the start the moving cross is always yellow, to tell it from the fixed one.
    val lineColor = signal(levelled || plumb != null && !aiming)
    val markColor = signal(levelled && tilted)
    val ringColor = signal(capturing || hit || plumb != null && !aiming && tilted)
    val ring = fade(aiming)
    val fill = fade(capturing, 0.35f)
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { here = true }
    val appear = fade(here)
    Box(
        Modifier.fillMaxSize().graphicsLayer { rotationZ = device.value; alpha = appear.value },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            fun line(from: Offset, to: Offset, color: Color, width: Dp = 1.5.dp) {
                drawLine(Color.Black.copy(alpha = 0.35f * color.alpha), from, to, (width + 2.dp).toPx(), StrokeCap.Round)
                drawLine(color, from, to, width.toPx(), StrokeCap.Round)
            }
            val steep = cross.value
            val radius = lerp(BOWL, RING, ring.value)
            // The two marks beside the line move in and become the notches of the ring.
            val notch = lerp(118.dp, radius + 5.dp, steep).toPx()
            val notchEnd = lerp(132.dp, radius + 11.dp, steep).toPx()
            val notchWidth = lerp(3.dp, 2.dp, steep)
            for (quarterTurn in 0..3) {
                val upright = quarterTurn % 2 == 1
                if (upright && steep == 0f) continue
                val color = markColor.value.let { if (upright) it.copy(alpha = it.alpha * steep) else it }
                rotate(quarterTurn * 90f) { line(center + Offset(notch, 0f), center + Offset(notchEnd, 0f), color, notchWidth) }
            }
            if (ring.value < 1f) {
                val arm = 6.dp.toPx()
                val color = Color.White.copy(alpha = 1f - ring.value)
                line(center - Offset(arm, 0f), center + Offset(arm, 0f), color)
                line(center - Offset(0f, arm), center + Offset(0f, arm), color)
            }
            val round = max(ring.value, steep)
            if (round > 0f) {
                val size = radius.toPx() * (0.6f + 0.4f * round)
                drawCircle(Color.Black.copy(alpha = 0.35f * round), size, style = Stroke(4.dp.toPx()))
                drawCircle(CameraChromeColors.levelerFocusSignal.copy(alpha = fill.value), size)
                drawCircle(ringColor.value.copy(alpha = round), size, style = Stroke(2.dp.toPx()))
            }
            // The line stands off the middle along its own upright, the cross anywhere.
            val down = height.value.dp.toPx()
            val lean = Math.toRadians(turn.value.toDouble())
            val hung = Offset((-sin(lean) * down).toFloat(), (cos(lean) * down).toFloat())
            val at = lerp(hung, Offset(spotX.value.dp.toPx(), spotY.value.dp.toPx()), steep)
            // The line leaves the middle free while passing it, the cross only the dot of a series.
            val clear = (RING + 8.dp).toPx()
            val gap = lerp(if (abs(down) < clear) sqrt(clear * clear - down * down) else 0f, (DOT + 4.dp).toPx() * ring.value, steep)
            val end = lerp(108.dp, lerp(10.dp, DOT + 14.dp, ring.value), steep).toPx()
            val color = lineColor.value.let { it.copy(alpha = it.alpha * lerp(1f, aimed.value, steep)) }
            withTransform({ translate(at.x, at.y); rotate(turn.value, center) }) {
                for (side in listOf(-1f, 1f)) {
                    line(center + Offset(side * gap, 0f), center + Offset(side * end, 0f), color)
                    if (steep > 0f) {
                        // Grows out of the line.
                        val tip = gap + (end - gap).coerceAtMost(20.dp.toPx()) * steep
                        line(center + Offset(0f, side * gap), center + Offset(0f, side * tip), color.copy(alpha = color.alpha * steep))
                    }
                }
            }
            for (dot in dots.sortedBy { it.alpha.value }) {
                val place = center + Offset(dot.x.value.dp.toPx(), dot.y.value.dp.toPx())
                drawCircle(Color.Black.copy(alpha = 0.35f), (DOT + 1.5.dp).toPx(), place, dot.alpha.value)
                drawCircle(dot.color.value, DOT.toPx(), place, dot.alpha.value)
            }
        }
        Row(
            // Further out than any dot or the line can get.
            Modifier.offset(y = REACH + 24.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .padding(horizontal = 12.dp, vertical = 5.dp).testTag("PANO_LEVEL"),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Reading(if (levelled) 0.0 else roll, levelled) { arm, color ->
                rotate(-20f) { drawLine(color, center - Offset(arm, 0f), center + Offset(arm, 0f), 1.5.dp.toPx(), StrokeCap.Round) }
            }
            Reading(if (aiming && tilted) 0.0 else shown, tilted) { arm, color ->
                val head = arm * 0.45f
                drawLine(color, center - Offset(0f, arm), center + Offset(0f, arm), 1.5.dp.toPx(), StrokeCap.Round)
                for (end in listOf(-1f, 1f)) for (side in listOf(-1f, 1f)) {
                    val tip = center + Offset(0f, end * arm)
                    drawLine(color, tip, tip + Offset(side * head, -end * head), 1.5.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
}

/** A small sign and whole degrees in a fixed width, so the numbers stand still while they change. */
@Composable
private fun Reading(value: Double, reached: Boolean, sign: DrawScope.(arm: Float, color: Color) -> Unit) {
    val color by signal(reached)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(14.dp)) { sign(6.dp.toPx(), color) }
        Text(
            stringResource(R.string.degrees, abs(value).roundToInt()),
            color = color,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.widthIn(min = 32.dp),
        )
    }
}
