package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.message
import de.falkloewert.cameraapp.feature.filmchen.rememberSavedText
import kotlinx.coroutines.CoroutineScope

/** What the bar offers for one gallery video instead of the project's (#389). */
internal class SingleBar(
    val changed: Boolean,
    val canReplace: Boolean, // false = a clip in a project's folder, not offered at all
    val usedByProject: Boolean,
    val originalFormat: Boolean,
    val onReplace: () -> Unit,
    val onAddToProject: () -> Unit,
)

/** Name, back, format, export and the menu of the editor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorTopBar(
    name: String,
    format: FilmFormat,
    readOnly: Boolean,
    editor: FilmchenEditorState,
    missing: Set<String>,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onRenameClick: () -> Unit,
    onBack: () -> Unit,
    onFormat: () -> Unit,
    onExport: () -> Unit,
    onSaveToGallery: (uri: String, onDone: (saved: Int, of: Int) -> Unit) -> Unit,
    kind: ClipKind? = null, // of the one gallery video
    captureFps: Float? = null,
    single: SingleBar? = null,
) {
    fun message(text: String, duration: SnackbarDuration = SnackbarDuration.Short) = snackbar.message(scope, text, duration)
    val selectFirst = stringResource(R.string.filmchen_editor_select_first)
    val alreadyInGallery = stringResource(R.string.filmchen_editor_to_gallery_already)
    val saving = stringResource(R.string.filmchen_saving_to_gallery)
    val savedText = rememberSavedText()
    val missingNoSave = stringResource(R.string.filmchen_editor_missing_no_save)
    val unchanged = stringResource(R.string.filmchen_video_unchanged)
    val used = stringResource(R.string.filmchen_video_used)
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            val rename = stringResource(R.string.filmchen_rename)
            Column {
                Text(
                    name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (single != null) Modifier else Modifier.clickable(onClickLabel = rename) { onRenameClick() },
                )
                if (kind != null) KindRow(kind, captureFps)
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.filmchen_back))
            }
        },
        actions = {
            OutlinedButton(
                onClick = onFormat,
                enabled = !readOnly,
                contentPadding = PaddingValues(start = 12.dp, end = 6.dp),
            ) {
                // "Automatisch" shows in the sheet; the bar needs the room for "Exportieren".
                Text(if (single?.originalFormat == true) stringResource(R.string.filmchen_video_format_original) else format.key)
                Icon(painterResource(R.drawable.ic_drop_down), contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Button(
                onClick = onExport,
                enabled = !readOnly && single?.changed != false,
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) { Text(stringResource(if (single != null) R.string.filmchen_video_save_copy else R.string.filmchen_export)) }
            if (!readOnly) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.filmchen_editor_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (single != null) {
                            if (single.canReplace) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.filmchen_video_replace)) },
                                    // Dimmed but tappable: the tap says why.
                                    modifier = Modifier.alpha(if (single.changed && !single.usedByProject) 1f else CameraUiMetrics.DisabledAlpha),
                                    onClick = {
                                        menuOpen = false
                                        when {
                                            single.usedByProject -> message(used)
                                            !single.changed -> message(unchanged)
                                            else -> single.onReplace()
                                        }
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.filmchen_video_add_to_project)) },
                                onClick = {
                                    menuOpen = false
                                    single.onAddToProject()
                                },
                            )
                            return@DropdownMenu
                        }
                        val piece = editor.selected
                        val pieceMissing = piece != null && piece.uri in missing
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.filmchen_editor_save_piece)) },
                            // Dimmed but tappable like the tools: the tap says why.
                            modifier = Modifier.alpha(if (piece != null && !piece.imported && !pieceMissing) 1f else CameraUiMetrics.DisabledAlpha),
                            onClick = {
                                menuOpen = false
                                when {
                                    piece == null -> message(selectFirst)
                                    pieceMissing -> message(missingNoSave)
                                    piece.imported -> message(alreadyInGallery)
                                    else -> {
                                        message(saving, SnackbarDuration.Indefinite) // until the result replaces it, else a second tap copies twice
                                        onSaveToGallery(piece.uri) { saved, of -> message(savedText(saved, of)) }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
    )
}

/** "Slo-mo 120 fps" as in the gallery's viewer: what the video is by itself, whatever tempo is chosen. */
@Composable
private fun KindRow(kind: ClipKind, captureFps: Float?) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(kind.icon), contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        Text(
            listOfNotNull(stringResource(kind.label), kind.rateText(captureFps)).joinToString(" "),
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
