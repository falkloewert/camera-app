package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal val SLOW_LABEL_WIDTH = 48.dp
private val DOT_STEP = 7.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SlowMotionRow(range: SlowMotion, onChange: (SlowMotion, Long) -> Unit, onFinish: () -> Unit) {
    val label = stringResource(R.string.gallery_slow_range)
    val color = CameraChromeColors.primaryGlyph
    val start = remember { MutableInteractionSource() }
    val end = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        val side = Modifier.widthIn(min = SLOW_LABEL_WIDTH)
        Text(stringResource(R.string.gallery_slow_motion), modifier = side, style = MaterialTheme.typography.labelMedium, color = color)
        RangeSlider(
            value = range.startMs.toFloat()..range.endMs.toFloat(),
            valueRange = 0f..range.durationMs.toFloat(),
            onValueChange = { values ->
                val next = range.move(values.start.roundToLong(), values.endInclusive.roundToLong())
                if (next != range) onChange(next, if (next.startMs != range.startMs) next.startMs else next.endMs - 1)
            },
            onValueChangeFinished = onFinish,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).testTag(GalleryTool.SLO_RANGE.name)
                .semantics { contentDescription = label },
            startInteractionSource = start,
            endInteractionSource = end,
            startThumb = { RangeHandle(start) },
            endThumb = { RangeHandle(end) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                    val left = size.width * range.startMs / range.durationMs
                    val right = size.width * range.endMs / range.durationMs
                    for (dot in rangeDots(size.width, left, right, DOT_STEP.toPx())) {
                        // Dots fade out under a handle, so none is cut in half or pops while dragging.
                        val away = minOf(abs(dot.x - left), abs(dot.x - right)).toDp()
                        val shown = ((away - 4.dp) / 4.dp).coerceIn(0f, 1f)
                        drawCircle(
                            color.copy(alpha = if (dot.slow) shown else shown * 0.5f),
                            (if (dot.slow) 2.dp else 1.25.dp).toPx(), Offset(dot.x, center.y),
                        )
                    }
                }
            },
        )
        Text(
            stringResource(R.string.gallery_slow_rate, range.factor.toString().removeSuffix(".0")),
            modifier = side, textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium, color = color,
        )
    }
}

/** Shorter than the playhead below. The box keeps the touch height, and its fixed width keeps the track still while the bar thins on touch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangeHandle(source: MutableInteractionSource) {
    Box(Modifier.size(4.dp, 48.dp), contentAlignment = Alignment.Center) {
        SliderDefaults.Thumb(source, thumbSize = DpSize(4.dp, 28.dp))
    }
}

internal data class RangeDot(val x: Float, val slow: Boolean)

/** One fixed grid over the whole clip, every other dot left out in slow motion: the handles decide which dots show, never where. */
internal fun rangeDots(width: Float, left: Float, right: Float, step: Float): List<RangeDot> {
    // Even, so that both ends of the clip keep their dot.
    val cells = (width / step / 2).roundToInt().coerceAtLeast(1) * 2
    return (0..cells).mapNotNull { index ->
        val x = width * index / cells
        val slow = x in left..right
        if (slow && index % 2 == 1) null else RangeDot(x, slow)
    }
}

@Composable
internal fun SavingCopy(source: Capture, range: SlowMotion, onCancel: () -> Unit, onDone: (String?) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(source.uri, range) {
        val uri = try {
            saveSlowMotionCopy(context, source, range)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        onDone(uri)
    }
    Working(stringResource(R.string.gallery_saving_copy), onCancel)
}

@Composable
internal fun Working(title: String, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) } },
    )
}
