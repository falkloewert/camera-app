package de.falkloewert.cameraapp.feature.filmchen

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import de.falkloewert.cameraapp.core.ui.components.HideStatusBarInDialog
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

/** Name of the Filmchen the running recording goes into, null if it goes to the normal album. */
@Composable
fun recordingName(state: FilmchenState): String? {
    val folder = state.recordingInto ?: return null
    val dateText = rememberDateText()
    return state.all.firstOrNull { it.folder == folder }?.let { FilmchenLabels.name(it, dateText) }
        ?: FilmchenLabels.pendingName(folder, dateText)
        ?: stringResource(R.string.filmchen)
}

/**
 * Round button right of the Foto/Video switch: off it is a plain film mark, on it is filled in the accent colour and
 * carries the clip count of the Filmchen the next clip goes to. The name shows in the sheet and while recording
 * ([FilmchenRecordingMark]). A tap opens [FilmchenSheet].
 */
@Composable
fun FilmchenButton(state: FilmchenState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val name = targetName(state)
    val clips = state.active?.clipCount
    val description = when {
        name == null -> stringResource(R.string.filmchen_chip_off_description)
        clips != null -> stringResource(R.string.filmchen_chip_on_count_description, name, pluralStringResource(R.plurals.filmchen_clips, clips, clips))
        else -> stringResource(R.string.filmchen_chip_on_description, name)
    }
    val on = name != null
    // The badge outside the button: inside, the button's round clip cuts it off.
    BadgedBox(
        badge = { if (clips != null) Badge(containerColor = scheme.inverseSurface, contentColor = scheme.inverseOnSurface) { Text("$clips") } },
        modifier = modifier,
    ) {
        IconButton(
            onClick = onClick,
            // primary like the active zoom; off it sits bare on the scrim like the settings button.
            colors = if (on) {
                IconButtonDefaults.filledIconButtonColors(containerColor = scheme.primary, contentColor = scheme.onPrimary)
            } else {
                IconButtonDefaults.iconButtonColors(contentColor = scheme.onSurface)
            },
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Icon(painter = painterResource(R.drawable.ic_filmchen), contentDescription = null)
        }
    }
}

/** Film mark and [name] beside the recording time while the clip goes into a Filmchen, in the chip's colours. */
@Composable
fun FilmchenRecordingMark(name: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val description = stringResource(R.string.filmchen_recording_description, name)
    Row(
        modifier = modifier
            .background(scheme.primary, CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_filmchen), contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(16.dp))
        Text(
            name,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = MAX_LABEL_WIDTH),
        )
    }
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
        HideStatusBarInDialog()
        // The way to the list stays in reach however many Filmchen are open.
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.filmchen_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { choose(onShowAll) }) { Text(stringResource(R.string.filmchen_all)) }
        }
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
                ChoiceRow(
                    title = stringResource(R.string.filmchen_off),
                    supporting = null,
                    selected = !state.target.enabled,
                    colors = colors,
                    onClick = { choose(onOff) },
                )
                if (state.choices.isNotEmpty()) HorizontalDivider()
            }
            items(state.choices, key = { it.folder }) { filmchen ->
                ChoiceRow(
                    title = FilmchenLabels.name(filmchen, dateText),
                    supporting = pluralStringResource(R.plurals.filmchen_clips, filmchen.clipCount, filmchen.clipCount) +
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
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    // Over the sheet, which stays open: the new name shows right away.
    renaming?.let { RenameFilmchenDialog(it, dateText, onRename, onDismiss = { renaming = null }, immersive = true) }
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
private val MAX_LABEL_WIDTH = 140.dp
