package de.falkloewert.cameraapp.feature.filmchen

import android.graphics.Bitmap
import android.util.Size
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.clipsUsedBesides
import de.falkloewert.cameraapp.core.ui.components.HideStatusBarInDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * All Filmchen in three sections: open, finished (exported and unchanged since), trash. Tapping an open or
 * finished one opens the editor; the menu exports it, continues filming into it (makes it the target, back to the
 * camera), saves its clips as copies into the gallery, duplicates (#293), renames, deletes (with confirmation) or restores. Each row
 * shows what its own clips occupy ([sizes], the total on top); a finished one can drop its clips and keep the film
 * (#118): it then stays in the list, locked, and can get them back for 30 days. [highlight] is the one the camera's thumbnail pointed
 * at. The trash is folded until tapped, also the next time the list opens (#346). [top] sits above the list, also above the empty note (the backup card after a reinstall).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmchenListScreen(
    state: FilmchenState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onExport: (String) -> Unit,
    onContinue: (String) -> Unit,
    onSaveToGallery: (folder: String, onDone: (saved: Int, of: Int) -> Unit) -> Unit,
    onDuplicate: (folder: String, name: String, onDone: (String?) -> Unit) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (folder: String, onFailed: () -> Unit) -> Unit,
    onRestore: (folder: String, onFailed: () -> Unit) -> Unit,
    onTrashClips: (folder: String, onFailed: (filmMissing: Boolean) -> Unit) -> Unit,
    onRestoreClips: (folder: String, onFailed: () -> Unit) -> Unit,
    sizes: suspend () -> FilmchenSizes,
    highlight: String? = null,
    now: () -> Long = System::currentTimeMillis,
    top: @Composable () -> Unit = {},
) {
    val dateText = rememberDateText()
    var renaming by remember { mutableStateOf<Filmchen?>(null) }
    var deleting by remember { mutableStateOf<Filmchen?>(null) }
    var trashingClips by remember { mutableStateOf<Filmchen?>(null) }
    // Null until known; asked again whenever a Filmchen changes (clips added, deleted, restored).
    val bytes by produceState<FilmchenSizes?>(null, state.all) { value = sizes() }
    val clipsTrashFailed = stringResource(R.string.filmchen_clips_trash_failed)
    val filmMissing = stringResource(R.string.filmchen_clips_film_missing)
    val clipsRestoreFailed = stringResource(R.string.filmchen_clips_restore_failed)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val deleteFailed = stringResource(R.string.filmchen_delete_failed)
    val restoreFailed = stringResource(R.string.filmchen_restore_failed)
    val saving = stringResource(R.string.filmchen_saving_to_gallery)
    val savedText = rememberSavedText()
    val copyWord = stringResource(R.string.filmchen_copy_word)
    val duplicated = stringResource(R.string.filmchen_duplicated)
    val duplicateFailed = stringResource(R.string.filmchen_duplicate_failed)
    fun message(text: String, duration: SnackbarDuration = SnackbarDuration.Short) = snackbar.message(scope, text, duration)
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.filmchen_all)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.filmchen_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            top()
            if (state.loaded && state.all.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.filmchen_empty), style = MaterialTheme.typography.bodyLarge)
                }
                return@Column
            }
            var trashOpen by rememberSaveable { mutableStateOf(false) }
            val listState = rememberLazyListState()
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                bytes?.let { sizes ->
                    item(key = "storage") {
                        Text(
                            stringResource(R.string.filmchen_storage_total, FilmchenLabels.size(sizes.total)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                val sections = listOf(
                    R.string.filmchen_section_open to state.open,
                    R.string.filmchen_section_finished to state.finished,
                    R.string.filmchen_section_trash to state.trash,
                )
                for ((title, list) in sections) {
                    if (list.isEmpty()) continue
                    if (title == R.string.filmchen_section_trash) {
                        item(key = TRASH_HEADER) {
                            TrashHeader(list.size, trashOpen) {
                                trashOpen = !trashOpen
                                if (trashOpen) scope.launch { listState.showBelow(TRASH_HEADER) }
                            }
                        }
                        if (!trashOpen) continue
                    } else {
                        item(key = "header-$title") { SectionHeader(stringResource(title)) }
                    }
                    items(list, key = { it.folder }) { filmchen ->
                        val inTrash = filmchen.deletedAt != null
                        // Finished: the export it is finished by; else the last one, which it changed since.
                        val exportedOn = (filmchen.currentExport ?: filmchen.lastExport)?.let { dateText(Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).toLocalDate()) }
                        FilmchenRow(
                            filmchen = filmchen,
                            name = FilmchenLabels.name(filmchen, dateText),
                            detail = buildString {
                                append(pluralStringResource(R.plurals.filmchen_clips, filmchen.clipCount, filmchen.clipCount))
                                append(" · ")
                                append(FilmchenLabels.duration(filmchen.totalDurationMs))
                                val deletedAt = filmchen.deletedAt
                                if (deletedAt != null) {
                                    val days = FilmchenLabels.daysLeft(deletedAt, now())
                                    append(" · ")
                                    append(pluralStringResource(R.plurals.filmchen_days_left, days, days))
                                } else if (filmchen.finished && exportedOn != null) {
                                    append(" · ")
                                    append(stringResource(R.string.filmchen_exported_on, exportedOn))
                                } else if (filmchen.customName != null) {
                                    // A date name already says the day.
                                    append(" · ")
                                    append(dateText(FilmchenLabels.day(filmchen)))
                                }
                                if (filmchen.clipsTrashed && !inTrash) {
                                    append(" · ")
                                    append(stringResource(R.string.filmchen_clips_deleted))
                                    val days = FilmchenLabels.daysLeft(filmchen.clipsTrashedAt ?: 0, now())
                                    if (days > 0) append(" (" + pluralStringResource(R.plurals.filmchen_days_left, days, days) + ")")
                                }
                                // Own clips only, gallery media do not count; not for the trash.
                                if (!inTrash) bytes?.byFolder?.get(filmchen.folder)?.let { append(" · " + FilmchenLabels.size(it)) }
                            },
                            note = if (!inTrash && !filmchen.finished && exportedOn != null) {
                                stringResource(R.string.filmchen_changed_since_export, exportedOn)
                            } else if (!inTrash && !filmchen.clipsTrashed && filmchen.folder in state.clipsNotTrashed && state.all.canFreeClips(filmchen)) {
                                // The tick at the export was not met (media store, clips of an earlier install): the menu can do it.
                                stringResource(R.string.filmchen_clips_not_trashed)
                            } else {
                                null
                            },
                            highlighted = filmchen.folder == highlight,
                            // In the trash only the menu restores, a stray tap must not; clipsTrashed opens read-only in the editor (#113).
                            onClick = if (inTrash) null else { { onOpen(filmchen.folder) } },
                            menu = if (inTrash) {
                                listOf(stringResource(R.string.filmchen_restore) to { onRestore(filmchen.folder) { message(restoreFailed) } })
                            } else if (filmchen.clipsTrashed) {
                                // Locked: no export, no filming, no copy to the gallery (the clips are in the trash).
                                listOfNotNull(
                                    if (FilmchenLabels.daysLeft(filmchen.clipsTrashedAt ?: 0, now()) > 0) {
                                        stringResource(R.string.filmchen_clips_restore) to { onRestoreClips(filmchen.folder) { message(clipsRestoreFailed) } }
                                    } else {
                                        null
                                    },
                                    stringResource(R.string.filmchen_rename) to { renaming = filmchen },
                                    stringResource(R.string.filmchen_delete) to { deleting = filmchen },
                                )
                            } else {
                                listOfNotNull(
                                    stringResource(R.string.filmchen_export) to { onExport(filmchen.folder) },
                                    stringResource(R.string.filmchen_continue) to { onContinue(filmchen.folder) },
                                    stringResource(R.string.filmchen_save_to_gallery) to {
                                        message(saving, SnackbarDuration.Indefinite) // until the result replaces it, else a second tap copies twice
                                        onSaveToGallery(filmchen.folder) { saved, of -> message(savedText(saved, of)) }
                                    },
                                    // Only a finished one (the film exists), and only if there are own clips to free.
                                    if (filmchen.finished && state.all.canFreeClips(filmchen)) {
                                        stringResource(R.string.filmchen_clips_trash) to { trashingClips = filmchen }
                                    } else {
                                        null
                                    },
                                    stringResource(R.string.filmchen_duplicate) to {
                                        onDuplicate(filmchen.folder, FilmchenLabels.copyName(FilmchenLabels.name(filmchen, dateText), copyWord)) { made ->
                                            message(if (made != null) duplicated.format(made) else duplicateFailed)
                                        }
                                    },
                                    stringResource(R.string.filmchen_rename) to { renaming = filmchen },
                                    stringResource(R.string.filmchen_delete) to { deleting = filmchen },
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    renaming?.let { filmchen ->
        RenameFilmchenDialog(filmchen, dateText, onRename, onDismiss = { renaming = null })
    }
    trashingClips?.let { filmchen ->
        AlertDialog(
            onDismissRequest = { trashingClips = null },
            title = { Text(stringResource(R.string.filmchen_clips_trash_title, FilmchenLabels.name(filmchen, dateText))) },
            text = { Text(stringResource(R.string.filmchen_clips_trash_text) + sharedNote(filmchen, state.all)) },
            confirmButton = {
                TextButton(onClick = {
                    onTrashClips(filmchen.folder) { missing -> message(if (missing) filmMissing else clipsTrashFailed) }
                    trashingClips = null
                }) { Text(stringResource(R.string.filmchen_clips_trash)) }
            },
            dismissButton = { TextButton(onClick = { trashingClips = null }) { Text(stringResource(R.string.filmchen_cancel)) } },
        )
    }
    deleting?.let { filmchen ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.filmchen_delete_title, FilmchenLabels.name(filmchen, dateText))) },
            text = { Text(stringResource(R.string.filmchen_delete_text) + sharedNote(filmchen, state.all)) },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(filmchen.folder) { message(deleteFailed) }
                    deleting = null
                }) { Text(stringResource(R.string.filmchen_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.filmchen_cancel)) } },
        )
    }
}

/** For the delete questions: clips another Filmchen uses stay (#293). Empty if there are none. */
@Composable
private fun sharedNote(filmchen: Filmchen, all: List<Filmchen>): String {
    val used = all.clipsUsedBesides(filmchen.folder)
    return if (!filmchen.clipsTrashed && filmchen.ownRecordings.any { it in used }) " " + stringResource(R.string.filmchen_delete_shared) else ""
}

/** Whether "Clips löschen" would free anything: own clips no other Filmchen uses (#293). */
internal fun List<Filmchen>.canFreeClips(filmchen: Filmchen): Boolean {
    val used = clipsUsedBesides(filmchen.folder)
    return !filmchen.clipsTrashed && filmchen.ownRecordings.any { it !in used }
}

/** What "In Galerie speichern" reports: [saved] of [of] clips copied, 0 of 0 = nothing of its own to copy. */
@Composable
internal fun rememberSavedText(): (saved: Int, of: Int) -> String {
    val resources = LocalContext.current.resources
    return remember(resources) {
        { saved, of ->
            when {
                of == 0 -> resources.getString(R.string.filmchen_nothing_to_save)
                saved == of -> resources.getQuantityString(R.plurals.filmchen_saved_to_gallery, saved, saved)
                saved == 0 -> resources.getString(R.string.filmchen_save_failed)
                else -> resources.getString(R.string.filmchen_saved_some, saved, of)
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

/** The trash's header: how many are in it, a tap unfolds them. */
@Composable
private fun TrashHeader(count: Int, open: Boolean, onToggle: () -> Unit) {
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "trash")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .clickableRow(onToggle)
            .semantics { if (open) collapse { onToggle(); true } else expand { onToggle(); true } }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = stringResource(R.string.filmchen_section_trash) + " ($count)",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Icon(
            painterResource(R.drawable.ic_drop_down),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            // Under the rows' menu dots.
            modifier = Modifier.padding(end = 12.dp).rotate(turn),
        )
    }
}

/** The trash is the last section: unfolded at the screen's lower edge its rows would stay out of sight. */
private suspend fun LazyListState.showBelow(header: Any) {
    val index = layoutInfo.visibleItemsInfo.firstOrNull { it.key == header }?.index ?: return
    snapshotFlow { layoutInfo.totalItemsCount }.first { it > index + 1 }
    animateScrollToItem(index)
}

private const val TRASH_HEADER = "header-trash"

@Composable
private fun FilmchenRow(
    filmchen: Filmchen,
    name: String,
    detail: String,
    note: String?,
    highlighted: Boolean,
    onClick: (() -> Unit)?,
    menu: List<Pair<String, () -> Unit>>,
) {
    var menuOpen by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(detail)
                // Exported once, changed since: the film no longer shows this state.
                if (note != null) Text(note, color = MaterialTheme.colorScheme.tertiary)
            }
        },
        leadingContent = { Thumbnail(filmchen.clips.firstOrNull()?.uri) },
        trailingContent = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.filmchen_menu, name))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    menu.forEach { (label, action) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            menuOpen = false
                            action()
                        })
                    }
                }
            }
        },
        // The item paints its own container, a background modifier would stay hidden behind it.
        colors = if (highlighted) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
        modifier = if (onClick != null) Modifier.clickableRow(onClick) else Modifier,
    )
}

/** First frame of the first clip; a plain tile while loading or when the clip is gone. */
@Composable
private fun Thumbnail(uri: String?) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, uri) {
        value = uri?.let {
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.loadThumbnail(it.toUri(), Size(THUMB_PX, THUMB_PX), null) }.getOrNull()
            }
        }
    }
    val shape = MaterialTheme.shapes.small
    val tile = Modifier.size(56.dp).clip(shape)
    bitmap?.let {
        Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = tile)
    } ?: Box(tile.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_filmchen), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Rename dialog; saving the shown date name unchanged keeps it a date name (it follows the locale). */
@Composable
internal fun RenameFilmchenDialog(
    filmchen: Filmchen,
    dateText: (LocalDate) -> String,
    onRename: (String, String) -> Unit,
    onDismiss: () -> Unit,
    immersive: Boolean = false,
) {
    val current = FilmchenLabels.name(filmchen, dateText)
    RenameDialog(
        current = current,
        immersive = immersive,
        onDone = { name ->
            if (name.trim() != current) onRename(filmchen.folder, name)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

/** Opens with the keyboard up and the name selected, so typing replaces it. */
@Composable
private fun RenameDialog(current: String, onDone: (String) -> Unit, onDismiss: () -> Unit, immersive: Boolean = false) {
    var text by remember { mutableStateOf(TextFieldValue(current, selection = TextRange(0, current.length))) }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filmchen_rename)) },
        text = {
            // Opened over the camera screen: keep its status bar hidden (the list keeps its bar).
            if (immersive) HideStatusBarInDialog()
            OutlinedTextField(
                value = text,
                onValueChange = { text = limitName(text, it, MAX_NAME) },
                singleLine = true,
                label = { Text(stringResource(R.string.filmchen_name)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onDone(text.text) }),
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(onClick = { onDone(text.text) }) { Text(stringResource(R.string.filmchen_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.filmchen_cancel)) } },
    )
}

/**
 * At most [max] characters, or the old length if a name from an own folder is longer: what goes over is cut from
 * the newly inserted text before the cursor, never from the old name, and never half an emoji.
 */
internal fun limitName(old: TextFieldValue, new: TextFieldValue, max: Int): TextFieldValue {
    val excess = new.text.length - maxOf(max, old.text.length)
    if (excess <= 0) return new
    val end = new.selection.start
    var start = end - excess
    if (start < 0) return old
    if (start > 0 && new.text[start].isLowSurrogate()) start--
    return TextFieldValue(new.text.removeRange(start, end), TextRange(start))
}

private const val THUMB_PX = 192
private const val MAX_NAME = 60

/** Shows [text] in place of any message still on screen. */
internal fun SnackbarHostState.message(scope: CoroutineScope, text: String, duration: SnackbarDuration = SnackbarDuration.Short) {
    scope.launch {
        currentSnackbarData?.dismiss()
        showSnackbar(text, duration = duration)
    }
}
