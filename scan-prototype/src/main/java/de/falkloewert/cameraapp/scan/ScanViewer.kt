package de.falkloewert.cameraapp.scan

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.*

internal class Viewpoint(model: Model? = null) {
    val vertical = if (model == null) 1 else -1
    var yaw by mutableFloatStateOf(model?.let { atan2(it.back.x, it.back.z) } ?: .65f)
    var tilt by mutableFloatStateOf(model?.let { asin(it.back.y.coerceIn(-1f, 1f)) } ?: .45f)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)

    fun scale(factor: Float, focus: Offset = Offset.Zero) {
        val old = zoom
        zoom = (zoom * factor).coerceIn(.5f, 10f)
        pan = focus + (pan - focus) * (zoom / old)
    }
}

@Composable
internal fun Sketch(library: ScanLibrary, points: List<Point>, restart: () -> Unit) {
    val entry = library.selected
    val busy = library.busy
    val model = library.model
    val progress = library.progress
    var view by remember(model) { mutableStateOf(Viewpoint(model)) }
    var confirm by remember { mutableStateOf(false) }
    fun close() {
        if (busy) return
        if (entry == null) confirm = true else library.close()
    }
    BackHandler { if (progress >= 0) library.stopTraining() else close() }
    if (progress >= 0) {
        val host = androidx.compose.ui.platform.LocalView.current
        DisposableEffect(host) {
            val original = host.keepScreenOn
            host.keepScreenOn = true
            onDispose { host.keepScreenOn = original }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(if (entry == null) R.string.discard else R.string.delete_question)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    if (entry == null) library.close() else library.delete(entry)
                }) { Text(stringResource(if (entry == null) R.string.leave else R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = ::close, enabled = !busy) { Text(stringResource(R.string.gallery)) }
            if (entry != null) TextButton(onClick = { confirm = true }, enabled = !busy) {
                Text(stringResource(R.string.delete))
            }
        }
        Text(entry?.let(::scanDate) ?: stringResource(R.string.sketch), style = MaterialTheme.typography.titleMedium)
        if (model == null) {
            Text(pluralStringResource(R.plurals.count, points.size, points.size))
            CloudView(points, Modifier.weight(1f).fillMaxWidth(), view)
        } else {
            Text(stringResource(R.string.splat_count, model.splats.size))
            SplatView(model, view, Modifier.weight(1f).fillMaxWidth().navigate(view))
        }
        if (progress >= 0) {
            Text(stringResource(R.string.training, progress))
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().padding(8.dp))
            TextButton(onClick = library::stopTraining) { Text(stringResource(R.string.skip)) }
            return@Column
        }
        val problem = library.error
        val captured = library.captureSummary
        when {
            problem != 0 -> Text(stringResource(problem), color = MaterialTheme.colorScheme.error)
            busy -> Text(stringResource(if (entry == null) R.string.saving else R.string.loading))
            captured != null -> Text(
                pluralStringResource(R.plurals.capture_saved, captured.frameCount, captured.frameCount, captured.width, captured.height),
                style = MaterialTheme.typography.bodySmall,
            )
            library.notice != 0 -> Text(stringResource(library.notice), style = MaterialTheme.typography.bodySmall)
            else -> Text(stringResource(R.string.gesture), style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { view.yaw += PI.toFloat() / 4 }) { Text(stringResource(R.string.rotate)) }
            TextButton(onClick = { view.tilt = if (view.tilt >= 1.4f) -1.4f else view.tilt + .35f }) {
                Text(stringResource(R.string.tilt))
            }
            IconButton(onClick = { view.scale(.8f) }) {
                val label = stringResource(R.string.zoom_out)
                Text("−", Modifier.semantics { contentDescription = label }, style = MaterialTheme.typography.headlineSmall)
            }
            IconButton(onClick = { view.scale(1.25f) }) {
                val label = stringResource(R.string.zoom_in)
                Text("+", Modifier.semantics { contentDescription = label }, style = MaterialTheme.typography.headlineSmall)
            }
            TextButton(onClick = { view = Viewpoint(model) }) { Text(stringResource(R.string.reset)) }
        }
        if (entry == null) {
            Button(onClick = { library.retry() }, enabled = !busy) { Text(stringResource(R.string.retry)) }
        } else {
            Button(onClick = restart, enabled = !busy) { Text(stringResource(R.string.new_scan)) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun Modifier.navigate(view: Viewpoint) = pointerInput(view) {
    awaitEachGesture {
        awaitFirstDown()
        do {
            val event = awaitPointerEvent()
            val delta = event.calculatePan()
            if (event.changes.count { it.pressed } > 1) {
                val focus = event.calculateCentroid()
                view.scale(event.calculateZoom(), focus - Offset(size.width / 2f, size.height / 2f))
                view.pan += delta
            } else {
                view.yaw += delta.x * 5 / size.width
                view.tilt = (view.tilt + view.vertical * delta.y * 4 / size.height).coerceIn(-1.57f, 1.57f)
            }
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
internal fun CloudView(points: List<Point>, modifier: Modifier) = CloudView(points, modifier, null)

@Composable
private fun CloudView(points: List<Point>, modifier: Modifier, controls: Viewpoint?) {
    val view = controls ?: remember { Viewpoint() }
    val origin = remember(points) {
        Point((points.minOf { it.x } + points.maxOf { it.x }) / 2,
            (points.minOf { it.y } + points.maxOf { it.y }) / 2,
            (points.minOf { it.z } + points.maxOf { it.z }) / 2)
    }
    val radius = remember(points) { sqrt(points.maxOf { it.distance2(origin) }).coerceAtLeast(.1f) }
    val target = modifier.clipToBounds()
    Canvas(if (controls == null) target else target.navigate(view)) {
        val scale = size.minDimension * .49f * view.zoom / radius
        val c = cos(view.yaw)
        val s = sin(view.yaw)
        val up = cos(view.tilt)
        val forward = sin(view.tilt)
        val focus = center + view.pan
        val dot = if (controls == null) .85.dp.toPx() else 1.6.dp.toPx() * sqrt(view.zoom)
        for (p in points) {
            val x = p.x - origin.x
            val y = p.y - origin.y
            val z = p.z - origin.z
            val back = s * x + c * z
            val screen = focus + Offset(c * x - s * z, forward * back - up * y) * scale
            if (screen.x < -dot || screen.x > size.width + dot || screen.y < -dot || screen.y > size.height + dot) continue
            val depth = (up * back + forward * y) / radius
            drawCircle(Color(p.rgb or 0xff000000.toInt()), dot * (1f + .2f * depth), screen, .82f + .18f * depth)
        }
    }
}
