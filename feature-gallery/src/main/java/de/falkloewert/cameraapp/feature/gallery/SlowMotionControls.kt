package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToLong

internal val SLOW_LABEL_WIDTH = 48.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SlowMotionRow(range: SlowMotion, onChange: (SlowMotion, Long) -> Unit, onFinish: () -> Unit) {
    val label = stringResource(R.string.gallery_slow_range)
    val color = CameraChromeColors.primaryGlyph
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
            track = {
                Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                    val left = size.width * range.startMs / range.durationMs
                    val right = size.width * range.endMs / range.durationMs
                    val step = 5.dp.toPx()
                    var x = 0f
                    while (x <= size.width) {
                        val slow = x in left..right
                        drawCircle(if (slow) color else color.copy(alpha = 0.6f), 1.5.dp.toPx(), Offset(x, center.y))
                        x += if (slow) step * 4 else step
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
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.gallery_saving_copy)) },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) } },
    )
}
