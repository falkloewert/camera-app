package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.falkloewert.cameraapp.core.media.filmchen.StabilizeLevel
import de.falkloewert.cameraapp.feature.filmchen.R

private enum class StabilizeChoice(val level: StabilizeLevel?, @param:StringRes val label: Int, @param:StringRes val hint: Int) {
    OFF(null, R.string.filmchen_editor_stabilize_off, R.string.filmchen_editor_stabilize_off_hint),
    NORMAL(StabilizeLevel.NORMAL, R.string.filmchen_editor_stabilize_choice_normal, R.string.filmchen_editor_stabilize_normal_hint),
    STRONG(StabilizeLevel.STRONG, R.string.filmchen_editor_stabilize_choice_strong, R.string.filmchen_editor_stabilize_strong_hint),
}

/**
 * Off, normal or strong, in place of the tools like [TempoScale] (Falk 2026-12-23, #291). It stays open after a choice,
 * so the levels compare with one tap each. [progress]: the chosen level is still being made.
 */
@Composable
internal fun StabilizeBar(level: StabilizeLevel?, progress: (() -> Float)?, onLevel: (StabilizeLevel?) -> Unit, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(TOOL_BAR_HEIGHT).padding(horizontal = 6.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = stringResource(R.string.filmchen_editor_tempo_back))
        }
        Row(Modifier.weight(1f).fillMaxHeight().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StabilizeChoice.entries.forEach { choice ->
                val chosen = choice.level == level
                val colors = MaterialTheme.colorScheme
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (chosen) colors.secondaryContainer else colors.surfaceContainerHigh)
                        .selectable(selected = chosen, role = Role.RadioButton) { if (!chosen) onLevel(choice.level) }
                        .padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(choice.label), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal)
                        if (chosen && progress != null) StabilizeRing(progress, Modifier.size(14.dp), stroke = 2.dp)
                    }
                    Text(
                        stringResource(choice.hint),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
