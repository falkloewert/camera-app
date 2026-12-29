package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import de.falkloewert.cameraapp.core.ui.components.RangeRow

@Composable
internal fun SlowMotionRow(range: SlowMotion, onChange: (SlowMotion, Long) -> Unit, onFinish: () -> Unit) {
    RangeRow(
        label = stringResource(R.string.gallery_slow_motion),
        tempo = stringResource(R.string.gallery_slow_rate, range.factor.toString().removeSuffix(".0")),
        description = stringResource(R.string.gallery_slow_range),
        tag = GalleryTool.SLO_RANGE.name,
        startMs = range.startMs,
        endMs = range.endMs,
        fromMs = 0,
        toMs = range.durationMs,
        slowInside = true,
        onChange = { start, end ->
            val next = range.move(start, end)
            if (next != range) onChange(next, if (next.startMs != range.startMs) next.startMs else next.endMs - 1)
        },
        onFinish = onFinish,
    )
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
