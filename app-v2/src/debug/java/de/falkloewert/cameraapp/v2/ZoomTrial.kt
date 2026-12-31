package de.falkloewert.cameraapp.v2

import android.graphics.SurfaceTexture
import android.os.Build
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import de.falkloewert.cameraapp.core.ui.components.*
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

@Composable
private fun trialSpec(): TrialCameraSpec? {
    val context = LocalContext.current.applicationContext
    val spec by produceState<TrialCameraSpec?>(null, context) {
        value = withContext(Dispatchers.IO) { runCatching { TrialCameraSpec.find(context) }.getOrNull() }
    }
    return spec
}

@Composable
internal fun ZoomTrialEntry(start: () -> Unit) {
    if (trialSpec() == null) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.zoom_trial), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Button(start, Modifier.heightIn(min = 48.dp).testTag(Control.ZOOM_TRIAL.name),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
            Text(stringResource(R.string.zoom_trial_start))
        }
    }
}

@Composable
internal fun ZoomTrial(rotation: Float, exit: () -> Unit) {
    val spec = trialSpec()
    if (spec == null || Build.VERSION.SDK_INT < 34) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            TextButton(exit) { Text(stringResource(R.string.zoom_trial_exit)) }
        }
        BackHandler(onBack = exit)
        return
    }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        TrialScreen(spec, rotation, exit)
    }
}

@RequiresApi(34)
@Composable
private fun TrialScreen(spec: TrialCameraSpec, rotation: Float, exit: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val camera = remember(spec) { TrialCamera(context, spec) }
    var main by remember { mutableStateOf<SurfaceTexture?>(null) }
    var corner by remember { mutableStateOf<SurfaceTexture?>(null) }
    val angle = rememberAnimatedGlyphRotation(rotation)
    val haptic = LocalHapticFeedback.current
    val zoom = camera.zoom
    val back = { if (!camera.busy) exit() }
    BackHandler(onBack = back)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        camera.close()
        exit()
    }
    DisposableEffect(camera) { onDispose { camera.close() } }
    val big = main
    val small = corner
    if (big != null && small != null) {
        LaunchedEffect(camera, big, small) { camera.start(big, small) }
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().semantics { testTagsAsResourceId = true },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(back, enabled = !camera.busy) { Text(stringResource(R.string.zoom_trial_exit), color = Color.White) }
            Text(stringResource(R.string.zoom_trial), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.zoom_trial_label), style = MaterialTheme.typography.labelSmall)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(3f / 4)) {
                TrialTexture(Modifier.fillMaxSize()
                    .pointerInput(camera) {
                        detectTransformGestures { _, _, scale, _ -> camera.changeZoom(camera.zoom.ratio * scale) }
                    }
                    .pointerInput(camera) {
                        detectTapGestures { camera.focus(it.x / size.width, it.y / size.height) }
                    }, available = { main = it }, destroyed = camera::close)
                // Keep both textures attached even with the extra requests off. No session rebuild at 15×.
                val visible = camera.live && zoom.overview
                val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(FADE_MS), label = "overview")
                val description = stringResource(R.string.zoom_trial_overview)
                val shape = MaterialTheme.shapes.medium
                Box(Modifier.padding(8.dp).fillMaxWidth(.32f).aspectRatio(3f / 4)
                    .graphicsLayer { this.alpha = alpha }.clip(shape).border(1.dp, Color.White, shape)
                    .then(if (visible) Modifier.testTag(Control.ZOOM_OVERVIEW.name)
                        .semantics { contentDescription = description }.pointerInput(Unit) { detectTapGestures { } }
                    else Modifier)) {
                    TrialTexture(Modifier.fillMaxSize(), available = { corner = it }, destroyed = camera::close,
                        updated = camera::cornerUpdated)
                    Canvas(Modifier.fillMaxSize()) {
                        val frame = size * zoom.frameFraction
                        val origin = Offset((size.width - frame.width) / 2, (size.height - frame.height) / 2)
                        drawRect(CameraChromeColors.overlayContainer, origin, frame, style = Stroke(4.dp.toPx()))
                        drawRect(CameraChromeColors.levelerFocusSignal, origin, frame, style = Stroke(2.dp.toPx()))
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            FadeAway(camera.overviewError.takeIf { it != 0 }) { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            FadeAway(camera.message.takeIf { it != 0 }) { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
        }
        val stops = listOf(5f, 10f, 15f, 20f, 30f)
        val active = stops.minBy { abs(it - zoom.ratio) }
        Presence(if (camera.busy) Presence.DIMMED else Presence.SHOWN) {
            ZoomControl(stops.map { ZoomChip(it, it == active, if (it == active) zoom.ratio else it) },
                5f..30f, camera::changeZoom, pinching = false, haptics = true, glyphAngle = angle)
        }
        ShutterButton(
            // Keep the button clickable while saving so every tap is counted (accepted or dropped).
            ShutterButtonState.PhotoIdle,
            onClick = {
                val before = camera.dropped
                camera.shoot(rotation.toInt())
                if (camera.dropped == before) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            // Tap counting: a tap while the previous shot is still saving must reach shoot() and be counted.
            enabled = camera.operational,
            modifier = Modifier.testTag("ZOOM_TRIAL_SHUTTER")
                .graphicsLayer { alpha = if (camera.busy) 0.6f else 1f },
        )
    }
}

@Composable
private fun TrialTexture(
    modifier: Modifier,
    available: (SurfaceTexture) -> Unit,
    destroyed: () -> Unit,
    updated: () -> Unit = {},
) {
    AndroidView(modifier = modifier, factory = { context ->
        TextureView(context).apply {
            keepScreenOn = true
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = available(t)
                override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureUpdated(t: SurfaceTexture) = updated()
                override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                    destroyed()
                    return true
                }
            }
        }
    })
}
