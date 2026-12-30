package de.falkloewert.cameraapp.scan

import android.annotation.SuppressLint
import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

/** Metres per second with the stick at its edge, a calm walk. */
private const val WALK = 1.2f
private const val RISE = .6f
/** Two fingers drag the room as if what one touches were this far away. */
private const val GRAB_DISTANCE = 2f
/** Finer than this makes no visible difference for splats, but costs frames. */
private const val SHORT_SIDE = 900
private const val SETTLE_MS = 120L

@Composable
internal fun ScanModel(library: ScanLibrary, entry: SavedScan, modifier: Modifier) {
    val loaded by produceState<Result<SplatCloud>?>(null, entry.splats) {
        value = null
        value = library.splats(entry)
    }
    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val result = loaded
        val cloud = result?.getOrNull()
        when {
            result == null -> Text(stringResource(R.string.loading))
            cloud == null -> Text(stringResource(R.string.load_failed), color = MaterialTheme.colorScheme.error)
            else -> Walk(cloud, Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun Walk(cloud: SplatCloud, modifier: Modifier) {
    var pose by remember(cloud) { mutableStateOf(cloud.entrance) }
    var stick by remember { mutableStateOf(Offset.Zero) }
    var rise by remember { mutableFloatStateOf(0f) }
    fun move(next: ScanPose) { pose = next.copy(eye = cloud.bounds.clamp(next.eye)) }

    val moving = stick != Offset.Zero || rise != 0f
    LaunchedEffect(moving, cloud) {
        if (!moving) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            val seconds = ((now - last) * 1e-9f).coerceAtMost(.1f)
            last = now
            move(pose.walk(stick.x * WALK * seconds, -stick.y * WALK * seconds, rise * RISE * seconds))
        }
    }
    Box(modifier) {
        SplatView(cloud, pose, Modifier.fillMaxSize().pointerInput(cloud) { explore({ pose }, ::move) })
        WalkStick(Modifier.align(Alignment.BottomStart).padding(8.dp)) { stick = it }
        Column(
            Modifier.align(Alignment.BottomEnd).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HoldButton("↑", stringResource(R.string.move_up)) { rise = if (it) 1f else 0f }
            HoldButton("↓", stringResource(R.string.move_down)) { rise = if (it) -1f else 0f }
            TextButton(onClick = { pose = cloud.entrance }) { Text(stringResource(R.string.reset)) }
        }
    }
}

/** One finger looks around, two fingers drag the room and pinch to move into it. What is touched stays under the finger. */
private suspend fun PointerInputScope.explore(pose: () -> ScanPose, move: (ScanPose) -> Unit) = awaitEachGesture {
    awaitFirstDown()
    do {
        val event = awaitPointerEvent()
        val pixel = 1 / focalLength(size.width, size.height)
        val delta = event.calculatePan() * pixel
        move(
            if (event.changes.count { it.pressed } > 1) {
                pose().shift(-delta.x * GRAB_DISTANCE, delta.y * GRAB_DISTANCE, ln(event.calculateZoom()) * GRAB_DISTANCE)
            } else {
                pose().turn(delta.x, delta.y)
            },
        )
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}

@Composable
private fun SplatView(cloud: SplatCloud, pose: ScanPose, modifier: Modifier) {
    key(cloud) {
        AndroidView(
            modifier = modifier,
            factory = { context -> SplatSurface(context, cloud, pose) },
            update = { it.look(pose) },
            onRelease = { it.close() },
        )
    }
}

@SuppressLint("ViewConstructor") // Never comes from a layout file.
private class SplatSurface(context: android.content.Context, cloud: SplatCloud, start: ScanPose) : GLSurfaceView(context) {
    private val renderer = SplatRenderer(cloud, start) { requestRender() }

    private val settle = Runnable {
        renderer.moving = false
        requestRender()
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            val scale = min(1f, SHORT_SIDE / min(w, h).coerceAtLeast(1).toFloat())
            holder.setFixedSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
        }
    }

    fun look(pose: ScanPose) {
        if (pose == renderer.pose) return
        renderer.pose = pose
        renderer.moving = true
        removeCallbacks(settle)
        postDelayed(settle, SETTLE_MS)
        requestRender()
    }

    fun close() {
        removeCallbacks(settle)
        onPause()
        renderer.close()
    }
}

/** Reports how far it is pushed: each direction from -1 to 1, down is positive. */
@Composable
private fun WalkStick(modifier: Modifier, push: (Offset) -> Unit) {
    var knob by remember { mutableStateOf(Offset.Zero) }
    val label = stringResource(R.string.walk)
    Box(
        modifier.size(120.dp).background(CameraChromeColors.overlayContainer, CircleShape).semantics { contentDescription = label }
            .pointerInput(Unit) {
                val reach = size.width / 2f
                fun follow(position: Offset) {
                    val offset = (position - Offset(reach, reach)) / reach
                    knob = offset / maxOf(1f, offset.getDistance())
                    push(knob)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    follow(down.position)
                    try {
                        drag(down.id) { it.consume(); follow(it.position) }
                    } finally {
                        knob = Offset.Zero
                        push(Offset.Zero)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.offset { IntOffset((knob.x * 36.dp.toPx()).roundToInt(), (knob.y * 36.dp.toPx()).roundToInt()) }
                .size(48.dp).background(CameraChromeColors.primaryGlyph, CircleShape),
        )
    }
}

@Composable
private fun HoldButton(glyph: String, label: String, held: (Boolean) -> Unit) {
    Box(
        Modifier.size(48.dp).background(CameraChromeColors.overlayContainer, CircleShape).semantics { contentDescription = label }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    held(true)
                    try { awaitRelease() } finally { held(false) }
                })
            },
        contentAlignment = Alignment.Center,
    ) { Text(glyph, style = MaterialTheme.typography.titleLarge) }
}
