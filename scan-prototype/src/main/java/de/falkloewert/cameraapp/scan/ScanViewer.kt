package de.falkloewert.cameraapp.scan

import android.net.Uri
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
    val running = entry?.let { library.runFor(it.stamp) }?.takeIf { it.running && it.stamp == entry?.stamp }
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
                run = library.runFor(entry.stamp),
                companion = library.companion,
                pcOnline = library.pcOnline,
                cancel = library::cancelRun,
                load = library::loadVariant,
                develop = { preset, remote -> develop(entry, preset, remote) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val splatsUri = entry.splats
                if (splatsUri != null) {
                    TextButton(onClick = { share(splatsUri) }, enabled = !busy) { Text(stringResource(R.string.share)) }
                }
                TextButton(onClick = restart, enabled = !busy && library.run?.occupiesPhone != true) { Text(stringResource(R.string.new_scan)) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
internal fun DevelopRun.progressLabel(): String {
    val label = when {
        state == DevelopRun.State.QUEUED -> stringResource(R.string.quality_waiting)
        stage == RoomDevelop.DOWNLOADING -> stringResource(R.string.stage_downloading)
        else -> stringResource(R.string.developing, percent)
    }
    if (etaSeconds == null) return label
    return label + " · " + when {
        etaSeconds < 10 -> stringResource(R.string.quality_finishing)
        etaSeconds < 60 -> stringResource(R.string.seconds_left, etaSeconds)
        else -> stringResource(R.string.minutes_left, etaSeconds / 60, etaSeconds % 60)
    }
}

@Composable
internal fun DevelopPanel(
    entry: SavedScan,
    run: DevelopRun?,
    companion: PairedComputer?,
    pcOnline: ReachableComputer?,
    cancel: () -> Unit,
    load: (Preset, ReachableComputer) -> Unit = { _, _ -> },
    develop: (Preset, ReachableComputer?) -> Unit,
) {
    entry.quality?.let { preset ->
        Text(stringResource(when (preset) {
            Preset.MAXIMUM -> R.string.quality_maximum
            Preset.MEDIUM -> R.string.quality_medium
            else -> R.string.quality_light
        }), style = MaterialTheme.typography.labelLarge)
    }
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
        Text(mine.progressLabel(), style = MaterialTheme.typography.titleMedium)
        if (mine.state != DevelopRun.State.QUEUED) {
            LinearProgressIndicator(progress = { mine.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(8.dp))
            if (mine.stage != RoomDevelop.DOWNLOADING) Text(stage, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
        return
    }
    if (entry.photos == 0) return
    val again = entry.room != null
    if (!again && companion == null) {
        Text(stringResource(R.string.develop_missing), style = MaterialTheme.typography.bodySmall)
        return
    }
    val pcReady = pcOnline?.takeIf { it.queue || !it.busy || it.busyJob == entry.stamp }
    // The phone would need 40 minutes for a lesser room.
    if (again && pcReady?.offersPresets != true) return
    val pcBusyOther = pcOnline?.takeIf { it.busy && it.busyJob != entry.stamp }
    val note = when {
        run?.running == true -> stringResource(R.string.busy_other)
        mine?.state == DevelopRun.State.FAILED -> mine.error ?: stringResource(R.string.develop_failed)
        pcReady != null -> stringResource(R.string.ready_on_computer, pcReady.computer.name)
        pcBusyOther != null -> stringResource(R.string.computer_busy, pcBusyOther.computer.name)
        companion != null -> stringResource(R.string.computer_offline_only, companion.name)
        else -> pluralStringResource(R.plurals.state_raw, entry.photos, entry.photos)
    }
    val canStart = run?.running != true && pcReady != null
    if (!again || mine?.state == DevelopRun.State.FAILED) {
        Text(note, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
    val start = {
        // Joins the run that is already going, or meets a computer without a choice.
        if (pcReady != null && (pcReady.busyJob == entry.stamp || !pcReady.offersPresets)) develop(Preset.FULL, pcReady) else ask = true
    }
    if (again) {
        TextButton(onClick = start, enabled = canStart) { Text(stringResource(if (pcReady?.variants == true) R.string.quality else R.string.develop_again)) }
    } else {
        Button(onClick = start, enabled = canStart) { Text(stringResource(R.string.develop)) }
    }
    if (ask && pcReady != null) {
        var estimates by remember { mutableStateOf(emptyMap<Preset, Int>()) }
        val files = androidx.compose.ui.platform.LocalContext.current.filesDir
        var available by remember(pcReady) { mutableStateOf<Set<Preset>?>(if (pcReady.variants) null else emptySet()) }
        var failed by remember(pcReady) { mutableStateOf(false) }
        LaunchedEffect(pcReady, entry.photos) {
            if (pcReady.variants) {
                available = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { CompanionClient.variants(pcReady, entry.stamp, java.io.File(files, "captures/Room-${entry.stamp}")) }.getOrNull()
                }
                failed = available == null
            }
            if (pcReady.queue) estimates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { CompanionClient.estimates(pcReady, entry.photos) }.getOrDefault(emptyMap())
            }
        }
        QualityDialog(again, estimates, available, failed, close = { ask = false }) {
            ask = false
            if (available?.contains(it) == true) load(it, pcReady) else develop(it, pcReady)
        }
    }
}

/** A tap on a quality starts at once. */
@Composable
internal fun QualityDialog(again: Boolean, estimates: Map<Preset, Int>, available: Set<Preset>?, failed: Boolean, close: () -> Unit, choose: (Preset) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.quality)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (again) R.string.quality_detail_again else R.string.quality_detail))
                if (failed) Text(stringResource(R.string.develop_pc_failed))
                listOf(
                    Triple(Preset.FULL, R.string.quality_light, R.string.quality_fast),
                    Triple(Preset.MEDIUM, R.string.quality_medium, R.string.quality_balanced),
                    Triple(Preset.MAXIMUM, R.string.quality_maximum, R.string.quality_slow),
                ).forEach { (preset, name, description) ->
                    FilledTonalButton(enabled = available != null, onClick = { choose(preset) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(stringResource(name), Modifier.weight(1f))
                        val seconds = estimates[preset]
                        Text(if (available == null) "…" else if (preset in available) stringResource(R.string.load_quality)
                            else if (seconds == null) stringResource(description) else
                            stringResource(R.string.about_minutes, ((seconds + 30) / 60).coerceAtLeast(1)), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Sketch(points: List<Point>, coverage: ByteArray?, modifier: Modifier) {
    var view by remember { mutableStateOf(Viewpoint()) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (coverage == null) Text(pluralStringResource(R.plurals.count, points.size, points.size))
        else Text(stringResource(R.string.coverage_key), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        if (points.isEmpty()) return@Column
        CloudView(points, Modifier.weight(1f).fillMaxWidth(), view, coverage)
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
internal fun CloudView(points: List<Point>, modifier: Modifier) = CloudView(points, modifier, null)

@Composable
private fun CloudView(points: List<Point>, modifier: Modifier, controls: Viewpoint?, coverage: ByteArray? = null) {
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
        for ((index, p) in points.withIndex()) {
            val x = p.x - origin.x
            val y = p.y - origin.y
            val z = p.z - origin.z
            val back = s * x + c * z
            val screen = focus + Offset(c * x - s * z, forward * back - up * y) * scale
            if (screen.x < -dot || screen.x > size.width + dot || screen.y < -dot || screen.y > size.height + dot) continue
            val depth = (up * back + forward * y) / radius
            val size = dot * (1f + .2f * depth)
            when (coverage?.get(index)) {
                CoverageLevel.MISSING.byteValue -> drawCircle(Color.DarkGray, size, screen)
                CoverageLevel.FEW.byteValue -> drawCircle(Color.LightGray, size, screen,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(size * .45f))
                else -> drawCircle(Color(p.rgb or 0xff000000.toInt()), size, screen, .82f + .18f * depth)
            }
        }
    }
}
