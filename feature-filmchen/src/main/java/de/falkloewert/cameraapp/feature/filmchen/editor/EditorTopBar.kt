package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
    onOverview: (() -> Unit)?,
    onSaveToGallery: (uri: String, onDone: (saved: Int, of: Int) -> Unit) -> Unit,
) {
    fun message(text: String, duration: SnackbarDuration = SnackbarDuration.Short) = snackbar.message(scope, text, duration)
    val selectFirst = stringResource(R.string.filmchen_editor_select_first)
    val alreadyInGallery = stringResource(R.string.filmchen_editor_to_gallery_already)
    val saving = stringResource(R.string.filmchen_saving_to_gallery)
    val savedText = rememberSavedText()
    val missingNoSave = stringResource(R.string.filmchen_editor_missing_no_save)
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Text(
                name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClickLabel = stringResource(R.string.filmchen_rename)) { onRenameClick() },
            )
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
                Text(format.key)
                Icon(painterResource(R.drawable.ic_drop_down), contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Button(
                onClick = onExport,
                enabled = !readOnly,
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) { Text(stringResource(R.string.filmchen_export)) }
            if (!readOnly) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.filmchen_editor_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (onOverview != null) DropdownMenuItem(text = { Text(stringResource(R.string.filmchen_editor_overview)) }, onClick = onOverview)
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
