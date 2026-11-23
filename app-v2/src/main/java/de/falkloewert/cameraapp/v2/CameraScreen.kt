package de.falkloewert.cameraapp.v2

import android.util.Size
import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.falkloewert.cameraapp.core.camera.CaptureMode
import de.falkloewert.cameraapp.core.ui.components.ModeBar
import de.falkloewert.cameraapp.core.ui.components.ShutterButton
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import de.falkloewert.cameraapp.core.ui.rotation.rememberAnimatedGlyphRotation
import de.falkloewert.cameraapp.core.ui.theme.CameraAppTheme
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

private const val THUMBNAIL_REQUEST_PX = 256
private const val TIMER_TICK_MS = 250L

/** Container color of controls floating over the live viewfinder. */
@Composable
private fun overlayContainer(): Color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f)

/**
 * The camera screen: full-bleed viewfinder (pinch to zoom) with the controls on a scrim at the bottom,
 * recording timer and snackbar on top, and a notice card when the camera is dead.
 */
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    state: CameraScreenState,
    onMicHintClick: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Fills the screen, so the frame is cropped to the screen shape. ponytail: capture is 4:3 (photo) or
    // 16:9 (video), so the image can show more than the viewfinder; add an aspect choice if it bothers.
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            keepScreenOn = true
        }
    }
    DisposableEffect(previewView, lifecycleOwner) {
        viewModel.bind(previewView.surfaceProvider, lifecycleOwner)
        onDispose { viewModel.unbind() }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val messageText = state.message?.let { stringResource(it.kind.textRes()) }
    LaunchedEffect(state.message?.id) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(checkNotNull(messageText))
        viewModel.onMessageShown(message.id)
    }

    val glyphAngle = rememberAnimatedGlyphRotation(state.glyphRotation)
    val chrome = CameraAppTheme.chromeColors

    Box(Modifier.fillMaxSize().background(chrome.cameraChromeBackground)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) viewModel.pinchZoom(zoom) }
            },
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = CameraSpacing.Sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.heightIn(min = CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
                when {
                    state.isRecording -> RecordingTimer(state.recordingStartedAt)
                    state.showMicHint -> MicHint(onMicHintClick)
                }
            }
            SnackbarHost(snackbarHostState)
        }

        state.notice?.let { notice ->
            NoticeCard(
                notice = notice,
                onRetry = { viewModel.bind(previewView.surfaceProvider, lifecycleOwner) },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Controls(
            viewModel = viewModel,
            state = state,
            glyphAngle = glyphAngle,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** Zoom buttons, mode selector and the shutter row on a bottom scrim. */
@Composable
private fun Controls(
    viewModel: CameraViewModel,
    state: CameraScreenState,
    glyphAngle: State<Float>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scrim = CameraAppTheme.chromeColors.shutterRowScrim
    val photo = stringResource(R.string.mode_photo)
    val video = stringResource(R.string.mode_video)
    val slowMotion = stringResource(R.string.mode_slow_motion)
    val modeItems = remember(state.modes, photo, video, slowMotion) {
        modeBarItems(state.modes) {
            when (it) {
                CaptureMode.PHOTO -> photo
                CaptureMode.VIDEO -> video
                CaptureMode.SLOW_MOTION -> slowMotion
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, scrim)))
            .navigationBarsPadding()
            .padding(top = CameraSpacing.Xl, bottom = CameraSpacing.Md),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ZoomChips(state.zoomChips, onZoom = viewModel::setZoom)
        Spacer(Modifier.height(CameraSpacing.Sm))
        ModeBar(
            modes = modeItems,
            selectedModeId = state.mode.modeBarId(),
            onModeSelected = { item ->
                state.modes.firstOrNull { it.modeBarId() == item.id }?.let(viewModel::selectMode)
            },
            modifier = Modifier.padding(horizontal = CameraSpacing.Lg),
            visible = !state.isRecording,
        )
        Spacer(Modifier.height(CameraSpacing.Md))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LastCaptureThumbnail(
                media = state.lastSaved,
                glyphAngle = glyphAngle,
                onClick = { media -> if (!openInGallery(context, media)) viewModel.onViewerMissing() },
                onMissing = viewModel::onThumbnailMissing,
            )
            ShutterButton(
                state = state.shutter,
                onClick = viewModel::onShutter,
                enabled = state.shutterEnabled,
                glyphRotationDegrees = state.glyphRotation,
            )
            FilledTonalIconButton(
                onClick = viewModel::switchLens,
                enabled = state.canSwitchLens,
                modifier = Modifier.size(SIDE_CONTROL_SIZE),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_flip_camera),
                    contentDescription = stringResource(R.string.switch_camera),
                    modifier = Modifier.graphicsLayer { rotationZ = glyphAngle.value },
                )
            }
        }
    }
}

private val SIDE_CONTROL_SIZE = 56.dp

@Composable
private fun ZoomChips(chips: List<ZoomChip>, onZoom: (Float) -> Unit) {
    if (chips.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val colors = FilterChipDefaults.filterChipColors(
        containerColor = overlayContainer(),
        labelColor = scheme.onSurface,
        selectedContainerColor = scheme.secondaryContainer,
        selectedLabelColor = scheme.onSecondaryContainer,
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { chip ->
            val label = ZoomFormatter.format(chip.ratio, isActive = chip.active)
            val description = stringResource(R.string.zoom_to, ZoomFormatter.format(chip.ratio, isActive = true))
            FilterChip(
                selected = chip.active,
                onClick = { onZoom(chip.ratio) },
                label = {
                    Text(
                        text = label,
                        modifier = Modifier.widthIn(min = 24.dp),
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center,
                    )
                },
                colors = colors,
                modifier = Modifier.semantics { contentDescription = description },
            )
        }
    }
}

/** Thumbnail of the last capture; tap opens it in the gallery. Counter-rotates with the glyphs. */
@Composable
private fun LastCaptureThumbnail(
    media: SavedMedia?,
    glyphAngle: State<Float>,
    onClick: (SavedMedia) -> Unit,
    onMissing: (String) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val bitmap by produceState<ImageBitmap?>(initialValue = null, media?.uri) {
        value = media?.let { m ->
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver
                        .loadThumbnail(m.uri.toUri(), Size(THUMBNAIL_REQUEST_PX, THUMBNAIL_REQUEST_PX), null)
                        .asImageBitmap()
                }
            }
            // Medium deleted meanwhile; other failures only leave the placeholder.
            if (loaded.exceptionOrNull() is FileNotFoundException) onMissing(m.uri)
            loaded.getOrNull()
        }
    }
    val description = stringResource(if (media != null) R.string.open_last_capture else R.string.no_capture_yet)
    Box(
        modifier = Modifier
            .size(SIDE_CONTROL_SIZE)
            .graphicsLayer { rotationZ = glyphAngle.value }
            .clip(shape)
            .background(overlayContainer())
            .border(1.dp, scheme.outline, shape)
            .semantics { contentDescription = description }
            .clickable(enabled = media != null, role = Role.Button) { media?.let(onClick) },
        contentAlignment = Alignment.Center,
    ) {
        val thumbnail = bitmap
        if (media != null && thumbnail != null) {
            Image(
                bitmap = thumbnail,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_photo_placeholder),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}

/** Red dot and running time, ticking from the recording start the ViewModel noted. */
@Composable
private fun RecordingTimer(startedAt: Long?) {
    val elapsed by produceState(initialValue = 0L, startedAt) {
        while (startedAt != null) {
            value = monotonicMillis() - startedAt
            delay(TIMER_TICK_MS)
        }
    }
    Surface(shape = CircleShape, color = overlayContainer()) {
        Row(
            modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).background(CameraAppTheme.chromeColors.videoAccent, CircleShape))
            Text(
                text = formatElapsed(elapsed),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** Video without microphone permission records silent clips; the chip says so and asks again on tap. */
@Composable
private fun MicHint(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val description = stringResource(R.string.mic_hint_description)
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(R.string.mic_hint), style = MaterialTheme.typography.labelLarge) },
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_mic_off),
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = overlayContainer(),
            labelColor = scheme.onSurface,
            leadingIconContentColor = scheme.onSurface,
        ),
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/** M3 dialog-style card in the middle of the dead viewfinder; only a failed start offers a retry. */
@Composable
private fun NoticeCard(notice: ViewfinderNotice, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (title, body) = notice.textRes()
    Surface(
        modifier = modifier.padding(CameraSpacing.Lg).widthIn(max = 360.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(CameraSpacing.Lg), verticalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, color = scheme.onSurface)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            if (notice == ViewfinderNotice.BIND_FAILED) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.notice_retry)) }
                }
            }
        }
    }
}

@StringRes
private fun MessageKind.textRes(): Int = when (this) {
    MessageKind.PHOTO_FAILED -> R.string.message_photo_failed
    MessageKind.RECORDING_FAILED -> R.string.message_recording_failed
    MessageKind.RECORDING_INTERRUPTED -> R.string.message_recording_interrupted
    MessageKind.NOT_READY -> R.string.message_not_ready
    MessageKind.UNSUPPORTED -> R.string.message_unsupported
    MessageKind.NO_VIEWER -> R.string.message_no_viewer
    MessageKind.GENERIC -> R.string.message_generic
}

/** Title and body string resources of a notice. */
private fun ViewfinderNotice.textRes(): Pair<Int, Int> = when (this) {
    ViewfinderNotice.CAMERA_IN_USE -> R.string.notice_in_use_title to R.string.notice_in_use_body
    ViewfinderNotice.CAMERA_DISABLED -> R.string.notice_disabled_title to R.string.notice_disabled_body
    ViewfinderNotice.DO_NOT_DISTURB -> R.string.notice_dnd_title to R.string.notice_dnd_body
    ViewfinderNotice.CAMERA_FATAL -> R.string.notice_fatal_title to R.string.notice_fatal_body
    ViewfinderNotice.CAMERA_ERROR -> R.string.notice_error_title to R.string.notice_error_body
    ViewfinderNotice.BIND_FAILED -> R.string.notice_bind_failed_title to R.string.notice_bind_failed_body
}
