package de.falkloewert.cameraapp.v2.sweep

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.camera.capability.CameraCapability
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.Presence
import de.falkloewert.cameraapp.core.ui.components.ShutterButton
import de.falkloewert.cameraapp.core.ui.components.ShutterButtonState
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.v2.R
import kotlin.math.roundToInt

/** Free sweep inside „Pano/360°“ (#268): grows a slit picture from the camera frames and saves the rebuilt full image. */
@Composable
internal fun SweepScreen(
    setup: SweepSetup,
    lens: CameraCapability,
    shutterBottom: Dp,
    viewfinder: @Composable (@Composable BoxScope.() -> Unit) -> Unit,
    thumbnail: @Composable () -> Unit,
    onClose: () -> Unit,
    chrome: @Composable BoxScope.(busy: Boolean, lens: CameraCapability) -> Unit,
) {
    val context = LocalContext.current
    val work by SweepQueue.work.collectAsStateWithLifecycle()
    var capture by remember { mutableStateOf<SweepCaptureView?>(null) }
    var state by remember { mutableStateOf(SweepCaptureState.OPENING) }
    var note by remember { mutableStateOf<String?>(null) }
    val busy = state == SweepCaptureState.RECORDING || state == SweepCaptureState.FINISHING
    val recording = state == SweepCaptureState.RECORDING
    BackHandler { if (recording) capture?.cancel() else onClose() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (recording) capture?.rescue() }
    LaunchedEffect(work.error) { if (work.error) note = null }

    val hint = when {
        state == SweepCaptureState.RECORDING -> stringResource(R.string.sweep_move)
        state == SweepCaptureState.FINISHING -> stringResource(R.string.sweep_saving)
        work.progress != null -> "${stringResource(R.string.sweep_building)} ${(work.progress!! * 100).roundToInt()}%"
        work.error -> stringResource(R.string.sweep_failed)
        note != null -> note!!
        state == SweepCaptureState.RESULT -> stringResource(R.string.sweep_saved)
        state == SweepCaptureState.CLOSED -> stringResource(R.string.camera_failed)
        else -> stringResource(R.string.sweep_ready)
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        viewfinder {
            AndroidView(
                factory = { ctx ->
                    SweepCaptureView(ctx, setup) { newState, message ->
                        state = newState
                        if (message != null) note = message
                        if (newState == SweepCaptureState.RESULT) SweepQueue.resume(context)
                    }.also { capture = it }
                },
                modifier = Modifier.fillMaxSize(),
            )
            Column(
                Modifier.padding(horizontal = 64.dp, vertical = 18.dp)
                    .background(CameraChromeColors.overlayContainer, MaterialTheme.shapes.large)
                    .padding(horizontal = 14.dp, vertical = 10.dp).testTag("GUIDE"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(hint, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = shutterBottom).padding(horizontal = CameraSpacing.Md),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                Presence(if (busy) Presence.GONE else Presence.SHOWN) { thumbnail() }
                Presence(if (recording) Presence.SHOWN else Presence.GONE, Modifier.wrapContentSize(unbounded = true)) {
                    TextButton(onClick = { capture?.cancel() }, modifier = Modifier.testTag("PANO_CANCEL")) { Text(stringResource(R.string.sweep_cancel)) }
                }
            }
            ShutterButton(
                state = if (recording) ShutterButtonState.PhotoStop else ShutterButtonState.PhotoIdle,
                enabled = when (state) {
                    SweepCaptureState.READY, SweepCaptureState.RESULT -> true
                    else -> false
                },
                contentDescription = stringResource(if (recording) R.string.sweep_stop else R.string.sweep_start),
                onClick = { if (recording) capture?.stop() else capture?.start() },
            )
            Box(Modifier.size(56.dp))
        }
        chrome(busy, lens)
    }
}
