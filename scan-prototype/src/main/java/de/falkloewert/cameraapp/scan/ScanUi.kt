package de.falkloewert.cameraapp.scan

import android.opengl.GLSurfaceView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import kotlin.math.*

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

@Composable
internal fun Welcome(message: Int, start: () -> Unit, settings: () -> Unit) {
    val links = LocalUriHandler.current
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Image(painterResource(R.drawable.ic_room), null, Modifier.size(160.dp))
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
        Text(stringResource(R.string.intro), textAlign = TextAlign.Center)
        if (message != 0) Text(stringResource(message), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        if (message == R.string.permission) {
            TextButton(onClick = settings) { Text(stringResource(R.string.settings)) }
        }
        CaptureButton(false, start)
        Text(stringResource(R.string.temporary), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.services), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { links.openUri("https://policies.google.com/privacy") }) {
            Text(stringResource(R.string.privacy))
        }
    }
}

@Composable
internal fun Viewfinder(view: GLSurfaceView, guide: Guide, stop: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        val chip = Modifier.background(CameraChromeColors.overlayContainer, CircleShape)
            .padding(horizontal = 16.dp, vertical = 8.dp)
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(pluralStringResource(R.plurals.count, guide.count, guide.count), chip, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            var hint by remember { mutableIntStateOf(R.string.starting) }
            LaunchedEffect(guide.hint) { if (guide.hint != 0) hint = guide.hint }
            Presence(if (guide.hint == 0) Presence.GONE else Presence.SHOWN) {
                Text(stringResource(hint), chip, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(16.dp))
            CaptureButton(true, stop)
        }
    }
}

@Composable
internal fun Sketch(points: List<Point>, restart: () -> Unit) {
    var turns by remember { mutableIntStateOf(0) }
    val angle by animateFloatAsState(.65f + turns * (PI / 4).toFloat(), label = "viewpoint")
    val center = remember(points) {
        Point((points.minOf { it.x } + points.maxOf { it.x }) / 2,
            (points.minOf { it.y } + points.maxOf { it.y }) / 2,
            (points.minOf { it.z } + points.maxOf { it.z }) / 2)
    }
    val radius = remember(points) { sqrt(points.maxOf { it.distance2(center) }).coerceAtLeast(.1f) }
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.sketch), style = MaterialTheme.typography.titleLarge)
        Text(pluralStringResource(R.plurals.count, points.size, points.size))
        Canvas(Modifier.weight(1f).fillMaxWidth()) {
            val scale = size.minDimension * .46f / radius
            val c = cos(angle)
            val s = sin(angle)
            for (p in points) {
                val x = p.x - center.x
                val y = p.y - center.y
                val z = p.z - center.z
                val back = s * x + c * z
                val screen = Offset(c * x - s * z, .6f * back - .8f * y)
                val alpha = .65f + .35f * (.8f * back + .6f * y) / radius
                drawCircle(Color.White, 1.5.dp.toPx(), this.center + screen * scale, alpha)
            }
        }
        Text(stringResource(R.string.discard), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TextButton(onClick = { turns++ }) { Text(stringResource(R.string.rotate)) }
            Button(onClick = restart) { Text(stringResource(R.string.new_scan)) }
        }
    }
}
