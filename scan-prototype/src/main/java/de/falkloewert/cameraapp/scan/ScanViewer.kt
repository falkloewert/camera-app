package de.falkloewert.cameraapp.scan

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.*

internal class Viewpoint {
    var yaw by mutableFloatStateOf(.65f)
    var tilt by mutableFloatStateOf(.45f)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)

    fun scale(factor: Float, focus: Offset = Offset.Zero) {
        val old = zoom
        zoom = (zoom * factor).coerceIn(.5f, 10f)
        pan = focus + (pan - focus) * (zoom / old)
    }
}

@Composable
internal fun ScanScreen(
    library: ScanLibrary,
    points: List<Point>,
    develop: (SavedScan, Preset, ReachableComputer?) -> Unit,
    share: (Uri) -> Unit,
    restart: () -> Unit,
) {
    val entry = library.selected
    val busy = library.busy
    val running = library.run?.takeIf { it.running && it.stamp == entry?.stamp }
    var confirm by remember { mutableStateOf(false) }
    fun close() {
        if (busy) return
        if (entry == null) confirm = true else library.close()
    }
    BackHandler { close() }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(if (entry == null) R.string.discard else R.string.delete_question)) },
            text = { if (entry != null) Text(stringResource(R.string.delete_detail)) },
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
            // The run still reads the photos.
            if (entry != null) TextButton(onClick = { confirm = true }, enabled = !busy && running == null) {
                Text(stringResource(R.string.delete))
            }
        }
        Text(entry?.let(::scanDate) ?: stringResource(R.string.sketch), style = MaterialTheme.typography.titleMedium)
        if (entry?.splats != null) {
            Room(library, entry, Modifier.weight(1f).fillMaxWidth())
        } else {
            Sketch(points, library.coverage, Modifier.weight(1f).fillMaxWidth())
        }
        when {
            library.error != 0 -> Text(stringResource(library.error), color = MaterialTheme.colorScheme.error)
            busy -> Text(stringResource(if (entry == null) R.string.saving else R.string.loading))
        }
        if (entry == null) {
            Button(onClick = { library.retry() }, enabled = !busy) { Text(stringResource(R.string.retry)) }
        } else {
            DevelopPanel(
                entry = entry,
                run = library.run,
                companion = library.companion,
                pcOnline = library.pcOnline,
                coverage = library.coverage,
                cancel = library::cancelRun,
                develop = { preset, remote -> develop(entry, preset, remote) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val splatsUri = entry.splats
                if (splatsUri != null) {
                    TextButton(onClick = { share(splatsUri) }, enabled = !busy) { Text(stringResource(R.string.share)) }
                }
                TextButton(onClick = restart, enabled = !busy && library.run?.running != true) { Text(stringResource(R.string.new_scan)) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
internal fun DevelopPanel(
    entry: SavedScan,
    run: DevelopRun?,
    companion: PairedComputer?,
    pcOnline: ReachableComputer?,
    coverage: ByteArray? = null,
    cancel: () -> Unit,
    develop: (Preset, ReachableComputer?) -> Unit,
) {
    var ask by remember(entry.stamp) { mutableStateOf(false) }
    val mine = run?.takeIf { it.stamp == entry.stamp }
    if (mine?.running == true) {
        val stage = when (mine.stage) {
            RoomDevelop.UPLOADING -> stringResource(R.string.stage_uploading)
            RoomDevelop.TRAINING -> pluralStringResource(R.plurals.stage_training, mine.splats, mine.splats)
            RoomDevelop.SAVING -> stringResource(R.string.saving)
            RoomDevelop.DOWNLOADING -> stringResource(R.string.stage_downloading)
            RoomDevelop.ALIGNING -> stringResource(R.string.stage_aligning)
            else -> stringResource(R.string.stage_preparing)
        }
        val title = if (mine.remote && !mine.remoteName.isNullOrBlank()) {
            stringResource(R.string.developing_on, mine.remoteName, mine.percent)
        } else {
            stringResource(R.string.developing, mine.percent)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator(progress = { mine.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(8.dp))
        Text(stage, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
        return
    }
    if (entry.photos == 0 || entry.room != null) return
    if (!RoomDevelop.available && companion == null) {
        Text(stringResource(R.string.develop_missing), style = MaterialTheme.typography.bodySmall)
        return
    }
    val pcReady = pcOnline?.takeIf { !it.busy || it.busyJob == entry.stamp }
    val pcBusyOther = pcOnline?.takeIf { it.busy && it.busyJob != entry.stamp }
    val note = when {
        run?.running == true -> stringResource(R.string.busy_other)
        mine?.state == DevelopRun.State.FAILED -> mine.error ?: stringResource(R.string.develop_failed)
        pcReady != null -> stringResource(R.string.ready_on_computer, pcReady.computer.name)
        pcBusyOther != null -> stringResource(R.string.computer_busy, pcBusyOther.computer.name)
        companion != null && RoomDevelop.available -> stringResource(R.string.computer_offline_local, companion.name)
        companion != null -> stringResource(R.string.computer_offline_only, companion.name)
        else -> pluralStringResource(R.plurals.state_raw, entry.photos, entry.photos)
    }
    val hasCoverageGaps = entry.preview != null && coverage != null && coverage.isNotEmpty() &&
        coverage.count { it == CoverageLevel.ENOUGH.byteValue } * 5 < coverage.size * 3
    if (hasCoverageGaps) {
        Text(
            stringResource(R.string.coverage_gaps_note),
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFFEE75C),
            textAlign = TextAlign.Center,
        )
    }
    val canStart = run?.running != true && (pcReady != null || (pcBusyOther == null && RoomDevelop.available))
    Text(note, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    Button(
        onClick = {
            if (pcReady != null) {
                develop(Preset.FULL, pcReady)
            } else {
                ask = true
            }
        },
        enabled = canStart,
    ) { Text(stringResource(R.string.develop)) }
    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text(stringResource(R.string.develop_question)) },
            text = {
                val detail = if (companion != null) {
                    stringResource(R.string.develop_detail_offline, companion.name)
                } else {
                    stringResource(R.string.develop_detail)
                }
                Text(detail)
            },
            confirmButton = {
                TextButton(onClick = { ask = false; develop(Preset.FULL, null) }) { Text(stringResource(R.string.develop)) }
            },
            dismissButton = {
                if (entry.preview == null) {
                    TextButton(onClick = { ask = false; develop(Preset.PREVIEW, null) }) { Text(stringResource(R.string.quick_preview)) }
                }
                TextButton(onClick = { ask = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun Sketch(points: List<Point>, coverage: ByteArray?, modifier: Modifier) {
    var view by remember { mutableStateOf(Viewpoint()) }
    val validCoverage = coverage?.takeIf { it.size == points.size }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (validCoverage != null) {
            CoverageLegend()
        } else {
            Text(pluralStringResource(R.plurals.count, points.size, points.size))
        }
        if (points.isEmpty()) return@Column
        CloudView(points, Modifier.weight(1f).fillMaxWidth(), view, validCoverage)
        Text(stringResource(R.string.gesture), style = MaterialTheme.typography.bodySmall)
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
            TextButton(onClick = { view = Viewpoint() }) { Text(stringResource(R.string.reset)) }
        }
    }
}

@Composable
private fun CoverageLegend() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 4.dp),
    ) {
        LegendDot(Color(0xFFE53935), stringResource(R.string.coverage_missing))
        LegendDot(Color(0xFFFEE75C), stringResource(R.string.coverage_few))
        LegendDot(Color(0xFFE0F2E9), stringResource(R.string.coverage_enough))
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium)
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
                view.tilt = (view.tilt + delta.y * 4 / size.height).coerceIn(-1.57f, 1.57f)
            }
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
internal fun CloudView(points: List<Point>, modifier: Modifier) = CloudView(points, modifier, null, null)

@Composable
private fun CloudView(points: List<Point>, modifier: Modifier, controls: Viewpoint?, coverage: ByteArray?) {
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
        for (i in points.indices) {
            val p = points[i]
            val x = p.x - origin.x
            val y = p.y - origin.y
            val z = p.z - origin.z
            val back = s * x + c * z
            val screen = focus + Offset(c * x - s * z, forward * back - up * y) * scale
            if (screen.x < -dot || screen.x > size.width + dot || screen.y < -dot || screen.y > size.height + dot) continue
            val depth = (up * back + forward * y) / radius
            val color = when (coverage?.get(i)) {
                CoverageLevel.MISSING.byteValue -> Color(0xFFE53935)
                CoverageLevel.FEW.byteValue -> Color(0xFFFEE75C)
                CoverageLevel.ENOUGH.byteValue -> Color(0xFFE0F2E9)
                else -> Color(p.rgb or 0xff000000.toInt())
            }
            drawCircle(color, dot * (1f + .2f * depth), screen, .82f + .18f * depth)
        }
    }
}
