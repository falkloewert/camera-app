package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.components.RepeatButton
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlin.math.roundToLong

private val TRACK_INSET = 2.dp

/** Absolute file time at the finger, including the final up event. No relative drag or touch-slop offset. */
internal fun sliderTimeMs(x: Float, width: Int, inset: Float, durationMs: Long): Long {
    val track = width - 2 * inset
    if (track <= 0f || durationMs <= 0L) return 0L
    return (((x - inset) / track).coerceIn(0f, 1f).toDouble() * durationMs).roundToLong()
}

/** The slider and preview share one file timeline. Only the clocks follow the chosen playback speed. */
@Composable
internal fun VideoControls(
    capture: Capture,
    video: VideoState,
    range: SlowMotion?,
    holdingStep: Boolean,
    onHold: (Boolean) -> Unit,
    onTouch: () -> Unit,
) {
    val context = LocalContext.current
    val duration = capture.durationMs.coerceAtLeast(0L)
    val mine = video.uri == capture.uri
    val position = if (mine) video.positionMs.coerceIn(0L, duration) else 0L
    val loaded = mine && video.ready && !video.failed && duration > 0L
    val enabled = loaded && !video.previewing
    val exact by produceState<VideoFrameIndex?>(null, loaded, duration) {
        value = if (loaded) loadVideoFrames(context, capture.uri.toUri(), duration) else null
    }
    val frames = exact ?: remember(duration, video.frameRate) { VideoFrameIndex.uniform(duration, video.frameRate) }
    val label = stringResource(R.string.gallery_position)
    val color = CameraChromeColors.primaryGlyph
    val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
    fun clock(ms: Long): String {
        val played = range?.playedMs(ms) ?: ms
        return if (mine && video.preciseTime) preciseDurationText(played) else durationText(played)
    }

    @Composable
    fun frameButton(back: Boolean) {
        val delta = if (back) -1 else 1
        val tool = if (back) GalleryTool.PREVIOUS_FRAME else GalleryTool.NEXT_FRAME
        RepeatButton(
            icon = if (back) R.drawable.ic_gallery_frame_back else R.drawable.ic_gallery_frame_next,
            description = stringResource(if (back) R.string.gallery_frame_back else R.string.gallery_frame_next),
            enabled = enabled && !video.scrubbing && frames.canStep(position, delta, video.afterPlayback),
            modifier = Modifier.testTag(tool.name),
            tint = color,
            startDelayMs = 350L,
            initialRepeatMs = 180L,
            minRepeatMs = 80L,
            onRepeatStart = { onHold(true) },
            onRepeatEnd = { onHold(false) },
        ) {
            onTouch()
            video.step(frames, delta)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val rowPad = if (range == null) 4.dp else 16.dp
        val sliderPad = if (range == null) 4.dp else 12.dp
        FilmstripPreview(
            capture, loaded, position.takeIf { mine && video.scrubbing },
            // Each frame button takes 48 dp. The Material thumb center stops 2 dp inside the track.
            Modifier.padding(horizontal = rowPad + 48.dp + sliderPad + TRACK_INSET),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock(position), style = style, color = color)
            Text(clock(duration), style = style, color = color)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = rowPad), verticalAlignment = Alignment.CenterVertically) {
            frameButton(back = true)
            val seekable = enabled && !holdingStep
            Box(Modifier.weight(1f).padding(horizontal = sliderPad)) {
                // Keep Material's keyboard and accessibility actions. Touch uses the absolute position below.
                Slider(
                    value = position.toFloat(),
                    onValueChange = {
                        onTouch()
                        video.scrub(it.roundToLong().coerceIn(0L, duration))
                    },
                    onValueChangeFinished = video::endScrub,
                    enabled = seekable,
                    valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                    colors = SliderDefaults.colors(inactiveTrackColor = color.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = label
                        stateDescription = durationText(range?.playedMs(position) ?: position)
                    },
                )
                Box(Modifier.matchParentSize().pointerInput(seekable, duration) {
                    if (!seekable) return@pointerInput
                    val inset = TRACK_INSET.roundToPx().toFloat()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        onTouch()
                        try {
                            video.scrub(sliderTimeMs(down.position.x, size.width, inset, duration))
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                val time = sliderTimeMs(change.position.x, size.width, inset, duration)
                                if (time != video.positionMs) video.scrub(time)
                                if (!change.pressed) break
                            }
                        } finally {
                            if (video.uri == capture.uri) video.endScrub()
                        }
                    }
                })
            }
            frameButton(back = false)
        }
    }
}
