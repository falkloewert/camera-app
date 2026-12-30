package de.falkloewert.cameraapp.scan

import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import java.text.DateFormat
import java.util.Date
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.falkloewert.cameraapp.core.ui.components.*
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlin.math.PI

@Composable
private fun CaptureButton(running: Boolean, action: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    ShutterButton(
        state = if (running) ShutterButtonState.PhotoStop else ShutterButtonState.PhotoIdle,
        contentDescription = stringResource(if (running) R.string.stop else R.string.start),
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            action()
        },
    )
}

/** Left of the shutter as in the video mode. White while the scan is paused. */
@Composable
private fun PauseButton(paused: Boolean, action: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilledIconButton(
        onClick = action,
        modifier = Modifier.size(56.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (paused) scheme.onSurface else CameraChromeColors.overlayContainer,
            contentColor = if (paused) scheme.surface else scheme.onSurface,
        ),
    ) {
        Icon(
            painterResource(if (paused) R.drawable.ic_resume else R.drawable.ic_pause),
            stringResource(if (paused) R.string.resume else R.string.pause),
        )
    }
}

@Composable
internal fun Welcome(
    library: ScanLibrary,
    message: Int,
    start: () -> Unit,
    pair: () -> Unit,
    settings: () -> Unit,
) {
    val links = LocalUriHandler.current
    val entries = library.entries
    LazyColumn(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        contentPadding = PaddingValues(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty()) Image(painterResource(R.drawable.ic_room), null, Modifier.size(128.dp))
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                Text(stringResource(R.string.intro), textAlign = TextAlign.Center)
                val problem = if (message != 0) message else library.error
                if (problem != 0) Text(stringResource(problem), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                if (message == R.string.permission) {
                    TextButton(onClick = settings) { Text(stringResource(R.string.settings)) }
                }
                CaptureButton(false, start)
                ComputerRow(library.companion, library.pcOnline, pair, library::removeComputer)
                Text(stringResource(R.string.storage), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.services), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { links.openUri("https://policies.google.com/privacy") }) {
                    Text(stringResource(R.string.privacy))
                }
            }
        }
        if (entries.isNotEmpty()) item {
            Text(stringResource(R.string.gallery), Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleLarge)
        }
        items(entries, key = { it.stamp }) { entry ->
            val cloud by produceState<List<Point>?>(null, entry) { value = library.read(entry) }
            val points = cloud
            Card(
                onClick = { if (points != null) library.open(entry, points) },
                enabled = points != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.size(88.dp).background(Color.Black, MaterialTheme.shapes.medium)) {
                        if (!points.isNullOrEmpty()) CloudView(points, Modifier.fillMaxSize())
                    }
                    Column {
                        Text(scanDate(entry), style = MaterialTheme.typography.titleMedium)
                        Text(scanState(entry, points, library.run))
                    }
                }
            }
        }
    }
}

@Composable
private fun ComputerRow(
    companion: PairedComputer?,
    online: ReachableComputer?,
    pair: () -> Unit,
    remove: () -> Unit,
) {
    if (companion == null) {
        OutlinedButton(onClick = pair) { Text(stringResource(R.string.pair_computer)) }
        return
    }
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(companion.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(if (online != null) R.string.computer_online else R.string.computer_offline),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = remove) { Text(stringResource(R.string.remove)) }
        }
    }
}

@Composable
private fun scanState(entry: SavedScan, points: List<Point>?, run: DevelopRun?): String = when {
    run?.running == true && run.stamp == entry.stamp -> stringResource(R.string.developing, run.percent)
    entry.room != null -> stringResource(R.string.state_room)
    entry.preview != null -> stringResource(R.string.state_preview)
    entry.photos > 0 -> pluralStringResource(R.plurals.state_raw, entry.photos, entry.photos)
    points == null -> stringResource(R.string.loading)
    else -> pluralStringResource(R.plurals.count, points.size, points.size)
}

internal fun scanDate(entry: SavedScan): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(entry.date))

@Composable
internal fun Viewfinder(view: GLSurfaceView, guide: Guide, pause: (Boolean) -> Unit, turn: (Float) -> Unit, stop: (String) -> Unit) {
    var paused by remember(view) { mutableStateOf(false) }
    fun set(value: Boolean) {
        paused = value
        pause(value)
    }
    // Turning the model from the edge of the screen is a back gesture too. It must not end the scan.
    BackHandler { if (paused) set(false) else stop("back") }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        ScanOverlay(guide, paused, ::set, turn) { stop("stop") }
    }
}

@Composable
internal fun ScanOverlay(guide: Guide, paused: Boolean, pause: (Boolean) -> Unit, turn: (Float) -> Unit, stop: () -> Unit) {
    // Every added photo: a bright frame around the picture, a white counter and the same tick as the camera shutter.
    // Swapping a photo for a better one shows nothing, the number stays the same.
    val flash = remember { Animatable(0f) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(guide.views) {
        if (guide.views == 0) return@LaunchedEffect
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        flash.snapTo(1f)
        flash.animateTo(0f, tween(450, easing = LinearEasing))
    }
    if (paused) Box(Modifier.fillMaxSize().pointerInput(Unit) {
        detectHorizontalDragGestures { change, x ->
            change.consume()
            turn(-x / size.width * PI.toFloat())
        }
    })
    Canvas(Modifier.fillMaxSize()) {
        if (flash.value > 0f) {
            val width = 10.dp.toPx()
            drawRoundRect(Color.White.copy(alpha = flash.value), Offset(width / 2, width / 2),
                Size(size.width - width, size.height - width), CornerRadius(40.dp.toPx()), Stroke(width))
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        val compact = maxHeight < 420.dp
        val diameter = if (compact) 104.dp else 136.dp
        val countWidth = (maxWidth - diameter - 8.dp).coerceAtLeast(64.dp)
        // Its fixed north would contradict the model.
        if (!paused) guide.plan?.let { ScanMap(it, Modifier.size(diameter).align(Alignment.TopStart)) }
        val chip = Modifier.background(CameraChromeColors.overlayContainer, CircleShape)
            .padding(horizontal = 16.dp, vertical = 8.dp)
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val scheme = MaterialTheme.colorScheme
            val full = guide.views >= MAX_CAPTURE_FRAMES
            val white = if (full) 1f else flash.value
            Text(
                stringResource(if (full) R.string.photos_full else R.string.photos_count, guide.views),
                Modifier.align(Alignment.End).widthIn(max = countWidth)
                    .background(lerp(CameraChromeColors.overlayContainer, scheme.onSurface, white), CircleShape)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                color = lerp(scheme.onSurface, scheme.surface, white),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.weight(1f))
            var hint by remember { mutableIntStateOf(R.string.starting) }
            LaunchedEffect(guide.hint) { if (guide.hint != 0) hint = guide.hint }
            Presence(if (guide.hint == 0) Presence.GONE else Presence.SHOWN) {
                Text(stringResource(hint, MAX_CAPTURE_FRAMES), chip, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                PauseButton(paused) { pause(!paused) }
                CaptureButton(true, stop)
                Spacer(Modifier.size(56.dp))
            }
        }
    }
}
