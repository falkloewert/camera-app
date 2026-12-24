package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.MissingClipCause
import de.falkloewert.cameraapp.feature.filmchen.R

/**
 * Bottom bar for a #118 "Clips gelöscht" Filmchen opened read-only (#113): only the atomic "Clips wiederherstellen"
 * action (or the 30-day expired notice), keeping the #118 invariant intact.
 */
@Composable
internal fun TrashedClipsBar(canRestore: Boolean, restoring: Boolean, onRestoreAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canRestore) {
            Button(onClick = onRestoreAll, enabled = !restoring) {
                Icon(painterResource(R.drawable.ic_restore), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.filmchen_clips_restore))
            }
        } else {
            Text(
                stringResource(R.string.filmchen_editor_clips_trashed_expired),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Bottom bar when a missing clip is selected (#113): all editing tools are locked.
 * - [MissingClipCause.IN_TRASH]: only "Wiederherstellen" (plus "Alle wiederherstellen (N)" when multiple clips are in trash).
 * - [MissingClipCause.NEEDS_PERMISSION]: "Zugriff erlauben" (never offers removal while clips might still exist).
 * - [MissingClipCause.PERMANENTLY_GONE] / [MissingClipCause.UNREADABLE] / [MissingClipCause.PICKER_IMPORT]:
 *   clear reason + non-destructive "Entfernen" so the Filmchen is never trapped permanently.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MissingClipBar(
    cause: MissingClipCause,
    restorableCount: Int,
    restoring: Boolean,
    onRestore: () -> Unit,
    onRestoreAll: () -> Unit,
    onGrantPermission: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (cause) {
            MissingClipCause.IN_TRASH -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(onClick = onRestore, enabled = !restoring) {
                        Icon(painterResource(R.drawable.ic_restore), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.filmchen_editor_missing_restore))
                    }
                    if (restorableCount > 1) {
                        FilledTonalButton(onClick = onRestoreAll, enabled = !restoring) {
                            Text(stringResource(R.string.filmchen_editor_missing_restore_all, restorableCount))
                        }
                    }
                }
            }
            MissingClipCause.NEEDS_PERMISSION -> {
                Text(
                    stringResource(R.string.filmchen_editor_missing_needs_permission),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                Button(onClick = onGrantPermission) {
                    Text(stringResource(R.string.filmchen_backup_access_allow))
                }
            }
            MissingClipCause.PERMANENTLY_GONE,
            MissingClipCause.UNREADABLE,
            MissingClipCause.PICKER_IMPORT,
            -> {
                val hint = when (cause) {
                    MissingClipCause.PERMANENTLY_GONE -> R.string.filmchen_editor_missing_gone
                    MissingClipCause.UNREADABLE -> R.string.filmchen_editor_missing_unreadable
                    MissingClipCause.PICKER_IMPORT -> R.string.filmchen_editor_missing_picker
                    else -> R.string.filmchen_editor_missing_gone
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = onRemove) {
                        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.filmchen_editor_remove))
                    }
                }
            }
        }
    }
}
