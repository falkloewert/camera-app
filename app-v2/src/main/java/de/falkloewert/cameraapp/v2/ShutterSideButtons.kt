package de.falkloewert.cameraapp.v2

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.ui.components.LOCKED_ALPHA
import de.falkloewert.cameraapp.feature.panorama.PanoramaQueue
import java.io.FileNotFoundException

internal val SIDE_CONTROL_SIZE = 56.dp

/** The white disc of the photo button while recording (#195) and its camera glyph. */
private val VIDEO_PHOTO_DISC = 40.dp
private val VIDEO_PHOTO_GLYPH = 22.dp

/** One look for the round buttons beside the shutter: see-through like the zoom pill (Falk 2026-12-23), on and off. */
@Composable
private fun sideButtonColors() = IconButtonDefaults.filledTonalIconButtonColors(
    containerColor = overlayContainer(),
    contentColor = MaterialTheme.colorScheme.onSurface,
    disabledContainerColor = overlayContainer(),
)

/** The lens switch right of the shutter, the same in every mode, also in a guided series. */
@Composable
internal fun LensSwitchButton(enabled: Boolean, glyphAngle: State<Float>, turn: State<Float>, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.LENS_SWITCH.name),
        colors = sideButtonColors(),
    ) {
        SwitchArrows(36.dp, glyphAngle, turn)
    }
}

/**
 * A photo while recording (#195), in the lens switch's place right of the shutter: a white disc with the camera, so
 * it reads as a small shutter from afar.
 */
@Composable
internal fun VideoPhotoButton(enabled: Boolean, glyphAngle: State<Float>, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.VIDEO_PHOTO.name),
        colors = sideButtonColors(),
    ) {
        // White like a rail button that is on; grey like a disabled button while the photo waits (lens switch, stop).
        val disc = MaterialTheme.colorScheme.primary.let { if (enabled) it else it.copy(alpha = LOCKED_ALPHA) }
        Box(Modifier.size(VIDEO_PHOTO_DISC).background(disc, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(R.drawable.ic_mode_photo),
                contentDescription = stringResource(R.string.video_photo),
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(VIDEO_PHOTO_GLYPH).graphicsLayer { rotationZ = glyphAngle.value },
            )
        }
    }
}

/** Pause or resume of a running video recording, in the thumbnail's place left of the shutter. */
@Composable
internal fun PauseButton(paused: Boolean, counting: Boolean, enabled: Boolean, glyphAngle: State<Float>, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(SIDE_CONTROL_SIZE).testTag(Control.PAUSE.name),
        colors = sideButtonColors(),
    ) {
        Icon(
            painter = painterResource(if (paused) R.drawable.ic_resume else R.drawable.ic_pause),
            // In the countdown to resume (#197) a tap cancels it, like the cross.
            contentDescription = stringResource(
                when {
                    counting -> R.string.shutter_cancel_countdown
                    paused -> R.string.resume_recording
                    else -> R.string.pause_recording
                },
            ),
            modifier = Modifier.graphicsLayer { rotationZ = glyphAngle.value },
        )
    }
}

/** Thumbnail of the last capture; tap opens the gallery there, without one its overview. Counter-rotates with the glyphs. */
@Composable
internal fun LastCaptureThumbnail(
    media: SavedMedia?,
    glyphAngle: State<Float>,
    onClick: () -> Unit,
    onMissing: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    // A screen that takes over (photo <-> pano) has the picture in its first frame, no placeholder in between (#374).
    val bitmap by produceState(initialValue = media?.let { ThumbnailCache.peek(it.uri) }, media?.uri, ThumbnailCache.generation) {
        value = media?.let { m ->
            val loaded = ThumbnailCache.loadThumbnail(context, m.uri)
            // Medium deleted meanwhile; other failures only leave the placeholder.
            if (loaded.exceptionOrNull() is FileNotFoundException) onMissing(m.uri)
            loaded.getOrNull()
        }
    }
    val description = stringResource(if (media != null) R.string.open_last_capture else R.string.open_gallery)
    val panorama by PanoramaQueue.work.collectAsStateWithLifecycle()
    Box(
        modifier = modifier
            .size(SIDE_CONTROL_SIZE)
            .graphicsLayer { rotationZ = glyphAngle.value }
            .clip(shape)
            .background(overlayContainer())
            .border(1.dp, scheme.outline, shape)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick),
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
        // A panorama is being stitched, it will appear here.
        panorama.progress?.let { progress ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxSize().padding(8.dp).testTag("PANO_PROGRESS"),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                )
            }
        }
    }
}
