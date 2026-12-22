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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.PanoramaCamera
import de.falkloewert.cameraapp.core.camera.capability.*
import de.falkloewert.cameraapp.core.camera.media.MediaConfig
import de.falkloewert.cameraapp.core.ui.components.ShutterButton
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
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
    // Straight up or down there is no horizon, so no roll either.
    val flat = pose != null && abs(pose.pitch) > 65
    val ready = pose != null && !steep && (vertical && flat || abs(pose.roll) < 25)
    val aims = pose?.let { now -> active?.let { it.targets.map { goal -> goal to it.plan.error(now, goal) } } }.orEmpty()
    val errors = aims.map { it.second }
    val aim = aims.minByOrNull { (_, way) -> hypot(way.right, way.up) }
    val error = aim?.second
    val roll = error?.roll ?: pose?.roll?.takeUnless { flat }
    // How far to tilt back or forth: to the next target, before the start to the horizon.
    val tilt = pose?.let { if (vertical && error != null) error.up else (aim?.first?.pitch ?: 0.0) - it.pitch }
    var onLevel by remember { mutableStateOf(false) }
    var onTilt by remember { mutableStateOf(false) }
    SideEffect {
        onLevel = roll != null && levelled(roll, onLevel)
        onTilt = tilt != null && levelled(tilt, onTilt)
    }
    // During a series a vibration means that a photo was taken, nothing else.
    LaunchedEffect(onLevel) {
        if (onLevel && series == null) preview.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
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
            if (tilt != null) {
                Guide(errors, roll, tilt, onLevel, onTilt, active?.capturing == true, (rotation - display) * 90f, front)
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
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = shutterBottom + 124.dp),
            enter = fadeIn(tween(250)), exit = fadeOut(tween(250)),
        ) {
            Row(Modifier.background(Color.Black.copy(alpha = .7f), CircleShape).testTag("PANO_LENS")) {
                for (value in listOf(wide, 1f)) {
                    TextButton(
                        enabled = !busy,
                        onClick = { zoom = value; message = null },
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (zoom == value) Color.White else Color.Transparent,
                            contentColor = if (zoom == value) Color.Black else Color.White,
                        ),
                    ) { Text(if (value == 1f) "1×" else stringResource(R.string.zoom, value)) }
                }
            }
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

/**
 * One horizon for both ways to hold the phone wrong: it turns with the [roll] and moves up and down with the [tilt],
 * until it lies between the two fixed marks. During a series it runs through the next target. The numbers say the same.
 * All of it turns with the device, not with the screen.
 */
@Composable
private fun Guide(
    errors: List<TargetError>,
    roll: Double?,
    tilt: Double,
    levelled: Boolean,
    tilted: Boolean,
    capturing: Boolean,
    angle: Float,
    mirrored: Boolean,
) {
    val signal = CameraChromeColors.levelerFocusSignal
    Box(Modifier.fillMaxSize().graphicsLayer { rotationZ = angle }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            fun line(from: Offset, to: Offset, color: Color, width: Dp = 1.5.dp) {
                drawLine(Color.Black.copy(alpha = 0.35f * color.alpha), from, to, (width + 2.dp).toPx(), StrokeCap.Round)
                drawLine(color, from, to, width.toPx(), StrokeCap.Round)
            }
            val reach = REACH.toPx()
            for (side in listOf(-1f, 1f)) {
                val mark = center + Offset(side * 118.dp.toPx(), 0f)
                line(mark, mark + Offset(side * 14.dp.toPx(), 0f), if (levelled && tilted) signal else Color.White, 3.dp)
            }
            if (roll != null) {
                val way = if (tilted) 0f else (-tilt * DEGREE.toPx()).toFloat().coerceIn(-reach, reach)
                val color = (if (levelled) signal else Color.White).copy(alpha = if (abs(way) < reach) 1f else 0.4f)
                // The roll belongs to the unmirrored photo, the horizon on the front preview tilts the other way.
                val turn = if (levelled) 0f else (if (mirrored) roll else -roll).toFloat()
                withTransform({ rotate(turn, center); translate(top = way) }) {
                    // Leaves the ring free while passing it.
                    val clear = (RING + 8.dp).toPx()
                    val gap = if (abs(way) < clear) sqrt(clear * clear - way * way) else 0f
                    for (side in listOf(-1f, 1f)) line(center + Offset(side * gap, 0f), center + Offset(side * 108.dp.toPx(), 0f), color)
                }
            }
            if (errors.isEmpty()) {
                val arm = 6.dp.toPx()
                line(center - Offset(arm, 0f), center + Offset(arm, 0f), Color.White)
                line(center - Offset(0f, arm), center + Offset(0f, arm), Color.White)
                return@Canvas
            }
            // The nearest dot counts, the one at the other end stays in the background.
            val near = errors.minBy { hypot(it.right, it.up) }
            drawCircle(Color.Black.copy(alpha = 0.35f), RING.toPx(), style = Stroke(4.dp.toPx()))
            if (capturing) drawCircle(signal.copy(alpha = 0.35f), RING.toPx())
            drawCircle(if (capturing || near.centered) signal else Color.White, RING.toPx(), style = Stroke(2.dp.toPx()))
            if (capturing) return@Canvas
            for (error in errors.sortedByDescending { hypot(it.right, it.up) }) {
                val alpha = if (error == near || errors.all { abs(hypot(it.right, it.up) - hypot(near.right, near.up)) < 8 }) 1f else 0.4f
                val way = Offset((if (mirrored) -error.right else error.right).toFloat(), -error.up.toFloat()) * DEGREE.toPx()
                val dot = center + if (way.getDistance() > reach) way * (reach / way.getDistance()) else way
                drawCircle(Color.Black.copy(alpha = 0.35f), (DOT + 1.5.dp).toPx(), dot, alpha)
                drawCircle(if (error.centered) signal else Color.White, DOT.toPx(), dot, alpha)
            }
        }
        Row(
            // Further out than any dot or the horizon can get.
            Modifier.offset(y = REACH + 24.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .padding(horizontal = 12.dp, vertical = 5.dp).testTag("PANO_LEVEL"),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (roll != null) Reading(roll, levelled) { arm, color ->
                rotate(-20f) { drawLine(color, center - Offset(arm, 0f), center + Offset(arm, 0f), 1.5.dp.toPx(), StrokeCap.Round) }
            }
            Reading(tilt, tilted) { arm, color ->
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
    val color = if (reached) CameraChromeColors.levelerFocusSignal else Color.White
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(14.dp)) { sign(6.dp.toPx(), color) }
        Text(
            stringResource(R.string.degrees, if (reached) 0 else abs(value).roundToInt()),
            color = color,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.widthIn(min = 32.dp),
        )
    }
}
