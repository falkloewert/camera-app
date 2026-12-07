package de.falkloewert.cameraapp.feature.filmchen

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Formats a day short in the user's locale, e.g. "7. Dez." or "Dec 7". */
@Composable
fun rememberDateText(): (LocalDate) -> String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) {
        val formatter = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale)
        val format: (LocalDate) -> String = { it.format(formatter) }
        format
    }
}

/** Name of what the next clip goes to: the active Filmchen, a new one, or null while off. */
@Composable
fun targetName(state: FilmchenState): String? {
    if (!state.target.enabled) return null
    val dateText = rememberDateText()
    return state.active?.let { FilmchenLabels.name(it, dateText) }
        ?: state.pendingFolder?.let { FilmchenLabels.pendingName(it, dateText) }
        ?: stringResource(R.string.filmchen_new)
}

/**
 * Head bar chip of the video modes: off it reads "Filmchen", on it names the Filmchen the next clip goes to and
 * its clip count. A tap opens [FilmchenSheet].
 */
@Composable
fun FilmchenChip(state: FilmchenState, containerColor: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val name = targetName(state)
    val clips = state.active?.clips?.size
    val label = when {
        name == null -> stringResource(R.string.filmchen)
        clips != null -> "$name · $clips"
        else -> name
    }
    val description = if (name == null) {
        stringResource(R.string.filmchen_chip_off_description)
    } else {
        stringResource(R.string.filmchen_chip_on_description, name)
    }
    val on = name != null
    AssistChip(
        onClick = onClick,
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = MAX_LABEL_WIDTH),
            )
        },
        leadingIcon = {
            Icon(
                painter = painterResource(R.drawable.ic_filmchen),
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (on) scheme.secondaryContainer else containerColor,
            labelColor = if (on) scheme.onSecondaryContainer else scheme.onSurface,
            leadingIconContentColor = if (on) scheme.onSecondaryContainer else scheme.onSurface,
        ),
        border = null,
        modifier = modifier.semantics { contentDescription = description },
    )
}

/** Film mark beside the recording time while the clip goes into a Filmchen. */
@Composable
fun FilmchenRecordingMark(modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(R.drawable.ic_filmchen),
        contentDescription = stringResource(R.string.filmchen_recording_description),
        tint = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.size(16.dp),
    )
}

/** Where the next clips go: one of the open Filmchen, a new one, or normal saving; plus the way to the list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmchenSheet(
    state: FilmchenState,
    onChoose: (String) -> Unit,
    onNew: () -> Unit,
    onOff: () -> Unit,
    onShowAll: () -> Unit,
    onRename: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val dateText = rememberDateText()
    var renaming by remember { mutableStateOf<Filmchen?>(null) }
    val choose = { action: () -> Unit -> action(); onDismiss() }
    val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            text = stringResource(R.string.filmchen_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                ChoiceRow(
                    title = state.pendingFolder?.let { FilmchenLabels.pendingName(it, dateText) }
                        ?.let { stringResource(R.string.filmchen_new_named, it) }
                        ?: stringResource(R.string.filmchen_new),
                    supporting = stringResource(R.string.filmchen_new_supporting),
                    selected = state.target.enabled && state.target.folder == null,
                    colors = colors,
                    onClick = { choose(onNew) },
                )
            }
            items(state.open, key = { it.folder }) { filmchen ->
                ChoiceRow(
                    title = FilmchenLabels.name(filmchen, dateText),
                    supporting = pluralStringResource(R.plurals.filmchen_clips, filmchen.clips.size, filmchen.clips.size) +
                        " · " + FilmchenLabels.duration(filmchen.totalDurationMs),
                    selected = state.target.enabled && state.target.folder == filmchen.folder,
                    colors = colors,
                    onClick = { choose { onChoose(filmchen.folder) } },
                    trailing = {
                        IconButton(onClick = { renaming = filmchen }) {
                            Icon(
                                painterResource(R.drawable.ic_edit),
                                contentDescription = stringResource(R.string.filmchen_rename_named, FilmchenLabels.name(filmchen, dateText)),
                            )
                        }
                    },
                )
            }
            item {
                ChoiceRow(
                    title = stringResource(R.string.filmchen_off),
                    supporting = null,
                    selected = !state.target.enabled,
                    colors = colors,
                    onClick = { choose(onOff) },
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text(stringResource(R.string.filmchen_all)) },
                    colors = colors,
                    modifier = Modifier.clickableRow { choose(onShowAll) },
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    // Over the sheet, which stays open: the new name shows right away.
    renaming?.let { RenameFilmchenDialog(it, dateText, onRename, onDismiss = { renaming = null }) }
}

@Composable
private fun ChoiceRow(
    title: String,
    supporting: String?,
    selected: Boolean,
    colors: ListItemColors,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = supporting?.let { { Text(it) } },
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        trailingContent = trailing,
        colors = colors,
        modifier = Modifier.clickableRow(onClick),
    )
}

internal fun Modifier.clickableRow(onClick: () -> Unit): Modifier = clickable(role = Role.Button, onClick = onClick)

/** Leaves room for the microphone hint beside the chip. */
private val MAX_LABEL_WIDTH = 160.dp
