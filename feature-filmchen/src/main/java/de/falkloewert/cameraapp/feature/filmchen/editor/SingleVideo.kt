package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import de.falkloewert.cameraapp.core.media.filmchen.SpeedRange
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.rememberDateText

/**
 * The gallery video being edited (#389). [inProjectFolder]: a clip of a project, which its original stays for.
 * [slowMotion], [timeLapse]: one of our own, by its name.
 */
data class VideoSource(
    val uri: String,
    val name: String,
    val takenMs: Long,
    val inProjectFolder: Boolean = false,
    val slowMotion: Boolean = false,
    val timeLapse: Boolean = false,
) {
    internal val kind get() = if (slowMotion) ClipKind.SLOW_MOTION else if (timeLapse) ClipKind.TIME_LAPSE else null
}

/**
 * One gallery video opened in the editor: a Filmchen with one piece that lives in memory only, never in the store.
 * [original] is the state it was opened with, [current] the edited one.
 */
data class VideoDraft(val source: VideoSource, val original: Filmchen, val current: Filmchen = original) {
    companion object {
        /** [range] as chosen in the gallery; the gallery keeps its own. */
        fun of(source: VideoSource, durationMs: Long, range: SpeedRange? = null): VideoDraft {
            val piece = FilmchenClip(source.uri, addedAt = source.takenMs, durationMs = durationMs, id = "p1", imported = true, speedRange = range)
            return VideoDraft(source, Filmchen(folder = "", createdAt = source.takenMs, clips = listOf(piece), updatedAt = 0))
        }
    }
}

/**
 * What differs when the editor shows one gallery video instead of a project. [usedByProject]: a project needs the file,
 * so it cannot be replaced. [projects] are offered by "Add to project"; [onAddToProject] gets null for a new one,
 * with adding the project opens to choose what comes next.
 */
class SingleVideo(
    val draft: VideoDraft,
    val usedByProject: Boolean,
    val projects: List<Filmchen>,
    val onAddToProject: (folder: String?, edited: Filmchen, adding: Boolean, onFailed: () -> Unit) -> Unit,
)

/** "Add to project": a new one first, then the open ones. */
@Composable
internal fun AddToProjectSheet(projects: List<Filmchen>, onPick: (folder: String?) -> Unit) {
    val dateText = rememberDateText()
    val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(R.string.filmchen_video_add_to_project), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        LazyColumn {
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.filmchen_new)) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_filmchen), contentDescription = null) },
                    colors = colors,
                    modifier = Modifier.clickable { onPick(null) },
                )
            }
            items(projects, key = { it.folder }) { f ->
                ListItem(
                    headlineContent = { Text(FilmchenLabels.name(f, dateText)) },
                    supportingContent = { Text(FilmchenLabels.duration(f.totalDurationMs)) },
                    colors = colors,
                    modifier = Modifier.clickable { onPick(f.folder) },
                )
            }
        }
    }
}

/** The plus behind a single video: more than one clip is a project. */
@Composable
internal fun MakeProjectDialog(onMake: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filmchen_video_make_project_title)) },
        text = { Text(stringResource(R.string.filmchen_video_make_project_text)) },
        confirmButton = { TextButton(onClick = onMake) { Text(stringResource(R.string.filmchen_video_make_project)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.filmchen_cancel)) } },
    )
}

@Composable
internal fun DiscardDialog(onDiscard: () -> Unit, onKeep: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.filmchen_video_discard_title)) },
        confirmButton = { TextButton(onClick = onDiscard) { Text(stringResource(R.string.filmchen_video_discard)) } },
        dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(R.string.filmchen_video_keep)) } },
    )
}
