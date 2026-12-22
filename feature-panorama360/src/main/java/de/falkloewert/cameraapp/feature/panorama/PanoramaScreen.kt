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
import androidx.compose.ui.graphics.drawscope.Stroke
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
    val limit = startLimit(vertical, checkNotNull(lens.shortTangent), zoom)
    val steep = pose != null && abs(pose.pitch) > limit
    // Straight up or down there is no roll. A vertical series then begins with a dot a little further back.
    val ready = pose != null && if (steep) vertical else abs(pose.roll) < 25
    val errors = pose?.let { now -> active?.targets?.map { now.errorTo(it) } }.orEmpty()
    val error = errors.minByOrNull { hypot(it.right, it.up) }
    var onLevel by remember { mutableStateOf(false) }
    SideEffect { onLevel = pose != null && levelled(pose.roll, onLevel) }
    // During a series a vibration means that a photo was taken, nothing else.
    LaunchedEffect(onLevel) {
        if (onLevel && series == null) preview.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
    val hint = when {
        message != null -> stringResource(checkNotNull(message))
        active != null -> stringResource(R.string.targets, active.count, active.plan.targets.size) + "  " +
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
        if (!ready || pose == null || series != null) return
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
                Guide(errors, pose.roll, onLevel, (rotation - display) * 90f, front)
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
                    LinearProgressIndicator(progress = { active.count.toFloat() / active.plan.targets.size })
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

/** Level line, always there, plus ring and dots while a series runs. Turns with the device, not with the screen. */
@Composable
private fun Guide(errors: List<TargetError>, roll: Double, levelled: Boolean, angle: Float, mirrored: Boolean) {
    Box(Modifier.fillMaxSize().graphicsLayer { rotationZ = angle }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            fun line(from: Offset, to: Offset, color: Color) {
                drawLine(Color.Black.copy(alpha = 0.45f), from, to, 4.dp.toPx())
                drawLine(color, from, to, 2.dp.toPx())
            }
            val outer = Offset(92.dp.toPx(), 0f)
            val inner = Offset(34.dp.toPx(), 0f)
            if (levelled) {
                line(center - outer, center + outer, CameraChromeColors.levelerFocusSignal)
            } else {
                // The roll belongs to the unmirrored photo, the horizon on the front preview tilts the other way.
                withTransform({ rotate((if (mirrored) roll else -roll).toFloat(), center) }) {
                    line(center - outer, center - inner, Color.White)
                    line(center + inner, center + outer, Color.White)
                }
            }
            if (errors.isEmpty()) {
                val mark = Offset(0f, 6.dp.toPx())
                line(center - mark, center + mark, if (levelled) CameraChromeColors.levelerFocusSignal else Color.White)
                return@Canvas
            }
            drawCircle(Color.Black.copy(alpha = 0.6f), 25.dp.toPx(), style = Stroke(5.dp.toPx()))
            drawCircle(Color.White, 25.dp.toPx(), style = Stroke(2.dp.toPx()))
            val span = size.minDimension * 0.36f
            // The nearest dot counts, the one at the other end stays in the background.
            val near = errors.minBy { hypot(it.right, it.up) }
            for (error in errors.sortedByDescending { hypot(it.right, it.up) }) {
                val alpha = if (error == near || errors.all { abs(hypot(it.right, it.up) - hypot(near.right, near.up)) < 8 }) 1f else 0.4f
                val x = (error.right / 30).toFloat().coerceIn(-1f, 1f) * span * if (mirrored) -1 else 1
                val y = -(error.up / 30).toFloat().coerceIn(-1f, 1f) * span
                val dot = center + Offset(x, y)
                drawCircle(Color.Black, 12.dp.toPx(), dot, alpha)
                drawCircle(if (error.centered) CameraChromeColors.levelerFocusSignal else Color.White, 10.dp.toPx(), dot, alpha)
            }
        }
        if (!levelled) {
            Text(
                stringResource(R.string.degrees, abs(roll)),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.offset(y = 48.dp)
                    .background(Color.Black.copy(alpha = 0.45f), MaterialTheme.shapes.small)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}
