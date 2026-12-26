package de.falkloewert.cameraapp.feature.filmchen

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import de.falkloewert.cameraapp.core.ui.format.dateLocale
import de.falkloewert.cameraapp.core.ui.theme.CameraUiMetrics
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Formats a day short, e.g. "7 Dec" or in the US "Dec 7". */
@Composable
fun rememberDateText(): (LocalDate) -> String {
    val locale = dateLocale(LocalConfiguration.current.locales[0])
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

/** [targetName] with its clip count, e.g. "25 Dec · 7 clips", or "New Filmchen"; null while off unless [turningOn]. */
@Composable
fun targetSummary(state: FilmchenState, turningOn: Boolean = false): String? {
    if (!state.target.enabled && !turningOn) return null
    val active = state.active ?: state.last.takeIf { turningOn } ?: return stringResource(R.string.filmchen_new)
    val clips = pluralStringResource(R.plurals.filmchen_clips, active.clipCount, active.clipCount)
    return "${FilmchenLabels.name(active, rememberDateText())} · $clips"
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
 * Round button in the rail top right (`Rail` in `:app-v2`): off it is a plain film mark, on it is filled in the accent
 * colour and carries the clip count of the Filmchen the next clip goes to. The name shows in the rail's capsule, the
 * sheet and while recording ([FilmchenRecordingMark]). A tap opens the capsule and, while off, switches on (#356).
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
            // primary like the active zoom; off it sits bare on the circle the rail puts behind it.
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

/**
 * The Filmchen card (#127): a switch on/off with what the next clips go to beside it, and below
 * "Aufnahmen speichern in" with a new Filmchen first and the open ones, dimmed while off (a tap switches on with
 * that one). The switch goes back to the last one like the rail's button (#356). A new one only starts with the next
 * clip, so off and on again leaves no empty Filmchen. Each open one has the pencil (rename) and the arrow straight into its editor ([onOpenEditor]), also
 * while off. All of them, also finished ones and the trash, are in the gallery (#117).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmchenSheet(
    state: FilmchenState,
    onChoose: (String) -> Unit,
    onNew: () -> Unit,
    onOn: () -> Unit,
    onOff: () -> Unit,
    onRename: (String, String) -> Unit,
    onOpenEditor: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val dateText = rememberDateText()
    var renaming by remember { mutableStateOf<Filmchen?>(null) }
    val choose = { action: () -> Unit -> action(); onDismiss() }
    val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    val on = state.target.enabled
    val newName = state.pendingFolder?.let { FilmchenLabels.pendingName(it, dateText) }
        ?.let { stringResource(R.string.filmchen_new_named, it) }
        ?: stringResource(R.string.filmchen_new)
    val title = stringResource(R.string.filmchen)
    // Fully open right away: no half state that a scroll up would first pull open.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        HideStatusBarInDialog()
        // Switch and heading stay put; only the list below scrolls.
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    targetName(state) ?: stringResource(R.string.filmchen_off_supporting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = on,
                onCheckedChange = { if (it) onOn() else onOff() },
                modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = title },
            )
        }
        Text(
            stringResource(R.string.filmchen_sheet_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
        )
        // Two and a half rows at most: the cut row shows there is more, the bar how much.
        // Opens at the chosen one (the new one is the first row).
        val chosen = state.choices.indexOfFirst { it.folder == state.target.folder }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = if (chosen >= 0) chosen + 1 else 0)
        val bar = MaterialTheme.colorScheme.outline
        LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = ROW_HEIGHT * 2.5f)
                .nestedScroll(KeepScroll)
                .scrollBar(list, bar),
        ) {
            item {
                ChoiceRow(
                    title = newName,
                    supporting = stringResource(R.string.filmchen_new_supporting),
                    selected = on && state.target.folder == null,
                    dimmed = !on,
                    colors = colors,
                    onClick = { choose(onNew) },
                )
            }
            items(state.choices, key = { it.folder }) { filmchen ->
                val name = FilmchenLabels.name(filmchen, dateText)
                ChoiceRow(
                    title = name,
                    supporting = pluralStringResource(R.plurals.filmchen_clips, filmchen.clipCount, filmchen.clipCount) +
                        " · " + FilmchenLabels.duration(filmchen.totalDurationMs),
                    selected = on && state.target.folder == filmchen.folder,
                    dimmed = !on,
                    colors = colors,
                    onClick = { choose { onChoose(filmchen.folder) } },
                    trailing = {
                        Row {
                            IconButton(onClick = { renaming = filmchen }) {
                                Icon(painterResource(R.drawable.ic_edit), contentDescription = stringResource(R.string.filmchen_rename_named, name))
                            }
                            IconButton(onClick = { choose { onOpenEditor(filmchen.folder) } }) {
                                Icon(painterResource(R.drawable.ic_open_editor), contentDescription = stringResource(R.string.filmchen_open_editor_named, name))
                            }
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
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
    dimmed: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    // Dimmed only the choice itself: rename and editor stay usable.
    val choice = Modifier.alpha(if (dimmed) CameraUiMetrics.DisabledAlpha else 1f)
    ListItem(
        headlineContent = { Text(title, modifier = choice) },
        supportingContent = supporting?.let { { Text(it, modifier = choice) } },
        leadingContent = { RadioButton(selected = selected, onClick = null, modifier = choice) },
        trailingContent = trailing,
        colors = colors,
        modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
    )
}

/**
 * Keeps what the list does not use for itself: scrolling or flinging past its top would otherwise drag the sheet
 * down or close it. The sheet still moves when dragged by itself.
 */
private val KeepScroll = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
}

/** A thin bar at the right edge while [list] can scroll, sized and placed by the rows in view. */
private fun Modifier.scrollBar(list: LazyListState, color: Color): Modifier = drawWithContent {
    drawContent()
    val info = list.layoutInfo
    val total = info.totalItemsCount
    val shown = info.visibleItemsInfo
    if (total == 0 || shown.isEmpty() || !(list.canScrollForward || list.canScrollBackward)) return@drawWithContent
    val rowHeight = shown.sumOf { it.size }.toFloat() / shown.size
    val content = rowHeight * total
    val thumb = (size.height * size.height / content).coerceIn(24.dp.toPx(), size.height)
    val scrolled = list.firstVisibleItemIndex * rowHeight + list.firstVisibleItemScrollOffset
    val top = (scrolled / (content - size.height).coerceAtLeast(1f)).coerceIn(0f, 1f) * (size.height - thumb)
    val width = 4.dp.toPx()
    drawRoundRect(color, Offset(size.width - width - 4.dp.toPx(), top), Size(width, thumb), CornerRadius(width / 2))
}

internal fun Modifier.clickableRow(onClick: () -> Unit): Modifier = clickable(role = Role.Button, onClick = onClick)

/** Leaves room for the microphone hint beside the chip. */
private val MAX_LABEL_WIDTH = 140.dp

/** A two-line list row, for the card's height of two and a half rows. */
private val ROW_HEIGHT = 72.dp
