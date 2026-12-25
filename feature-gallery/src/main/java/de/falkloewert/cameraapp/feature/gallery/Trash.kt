package de.falkloewert.cameraapp.feature.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.gallery.Capture
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.Locked

/** What to do with captures in the trash. [busy]: some are on their way. */
internal class TrashActions(private val busy: Boolean, private val onRestore: (List<Capture>) -> Unit, private val onDelete: (List<Capture>) -> Unit) {
    @Composable
    fun Buttons(captures: () -> List<Capture>) {
        Action(R.drawable.ic_gallery_restore, stringResource(R.string.gallery_restore), enabled = !busy) { onRestore(captures()) }
        Action(R.drawable.ic_gallery_delete_forever, stringResource(R.string.gallery_delete_forever), enabled = !busy) { onDelete(captures()) }
    }
}

/** The gallery's look into the system's trash; [selection] and what goes with it as in the [Overview]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashPage(
    onBack: () -> Unit,
    selection: List<Capture>?,
    selectionTop: @Composable (List<Capture>) -> Unit,
    selectionActions: @Composable (List<Capture>) -> Unit,
    captures: @Composable () -> Unit,
) {
    Scaffold(
        topBar = {
            Column {
                Box {
                    Locked(selection != null) {
                        TopAppBar(
                            title = { Text(stringResource(R.string.gallery_trash)) },
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(painterResource(R.drawable.ic_gallery_back), contentDescription = stringResource(R.string.gallery_back))
                                }
                            },
                        )
                    }
                    FadeAway(selection) { selectionTop(it) }
                }
                Text(
                    stringResource(R.string.gallery_trash_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
        },
    ) { padding ->
        val top = PaddingValues(top = padding.calculateTopPadding())
        Box(Modifier.fillMaxSize().padding(top).consumeWindowInsets(top)) {
            captures()
            FadeAway(selection, Modifier.align(Alignment.BottomCenter)) { selectionActions(it) }
        }
    }
}

/** The one question before something is gone for good; [missing] of the [count] captures are a gap in a film then. */
@Composable
internal fun DeleteQuestion(count: Int, missing: Int, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val gap = when {
        missing == 0 -> ""
        count == 1 -> " " + stringResource(R.string.gallery_delete_missing_one)
        else -> " " + pluralStringResource(R.plurals.gallery_delete_missing, missing, missing)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.gallery_delete_title, count, count)) },
        text = { Text(stringResource(R.string.gallery_delete_text) + gap) },
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.gallery_delete_forever)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.gallery_cancel)) } },
    )
}
