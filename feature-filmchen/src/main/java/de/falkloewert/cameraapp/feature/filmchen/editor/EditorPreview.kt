package de.falkloewert.cameraapp.feature.filmchen.editor

import android.graphics.Bitmap
import android.view.LayoutInflater
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.image.ImageOutput
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.rememberDateText
import java.time.LocalDate

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun Preview(
    player: ExoPlayer,
    layers: @Composable () -> Unit,
    stillOutput: ImageOutput,
    ratio: Float, // width to height of the frame
    fit: Boolean,
    still: Bitmap?,
    stillFit: Boolean,
    stillScale: Float,
    stepped: Bitmap?,
    peek: Bitmap?,
    stabilizing: (() -> Float)?,
    note: String?,
    missing: Boolean,
    trashedDaysLeft: Int?,
    trashEndsOn: LocalDate?,
    progress: Float,
    modifier: Modifier,
) {
    Box(modifier.fillMaxWidth().background(CameraChromeColors.cameraChromeBackground), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .padding(8.dp)
                .aspectRatio(ratio)
                .clipToBounds()
                .border(1.dp, Color.White.copy(alpha = 0.16f)),
        ) {
            Box(Modifier.fillMaxSize()) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.filmchen_player_view, null) as PlayerView).also {
                            it.player = player
                            player.setImageOutput(stillOutput) // after PlayerView took it: photos show in the Image over it
                        }
                    },
                    update = {
                        it.resizeMode = if (fit) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                layers()
            }
            still?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = null,
                    contentScale = if (stillFit) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground).graphicsLayer { scaleX = stillScale; scaleY = stillScale },
                )
            }
            stepped?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground))
            }
            if (missing && peek == null) {
                Column(
                    Modifier.fillMaxSize().background(Color(0xFF141414)).padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_warning),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.filmchen_editor_missing),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            peek?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize().background(CameraChromeColors.cameraChromeBackground))
            }
            if (stabilizing != null && peek == null && !missing) {
                Box(
                    Modifier.align(Alignment.Center).size(64.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { StabilizeRing(stabilizing, Modifier.size(44.dp)) }
            }
            FadeAway(note, Modifier.align(Alignment.BottomCenter)) {
                Text(
                    it,
                    color = CameraChromeColors.primaryGlyph,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(12.dp)
                        .background(Color.Black.copy(alpha = 0.7f), MaterialTheme.shapes.medium)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            // Clips in the trash still play for the app that made them: dim them, so they never look editable.
            if (trashedDaysLeft != null && trashEndsOn != null) TrashedVeil(trashedDaysLeft, trashEndsOn)
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress.coerceIn(0f, 1f)).height(3.dp).background(MaterialTheme.colorScheme.primary))
    }
}

/** Over the preview of a Filmchen whose clips are in the trash: what it is and when the trash empties. */
@Composable
internal fun TrashedVeil(days: Int, endsOn: LocalDate) {
    Column(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = CameraChromeColors.primaryGlyph, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.filmchen_editor_clips_in_trash), style = MaterialTheme.typography.titleMedium, color = CameraChromeColors.primaryGlyph, textAlign = TextAlign.Center)
        Text(
            pluralStringResource(R.plurals.filmchen_editor_clips_trash_ends, days, days, rememberDateText()(endsOn)),
            style = MaterialTheme.typography.bodyMedium,
            color = CameraChromeColors.primaryGlyph.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
    }
}
