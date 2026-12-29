package de.falkloewert.cameraapp.feature.filmchen.export

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.canFreeClips
import de.falkloewert.cameraapp.feature.filmchen.editor.ClipInfo
import de.falkloewert.cameraapp.feature.filmchen.editor.probeClip
import de.falkloewert.cameraapp.feature.filmchen.rememberDateText
import java.time.Instant
import java.time.ZoneId

/**
 * The export sheet over whatever screen is showing, as long as [FilmchenExporter.job] is set: choose "Film" or
 * "Für Schnitt-Apps", then the progress (not dismissable, only cancelled), then the result. [filmchen] is the
 * current state of the job's Filmchen (null = gone), [all] for names that must not clash, [albumName] e.g.
 * "Falks Kamera".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
    job: ExportJob,
    filmchen: Filmchen?,
    all: List<Filmchen>,
    albumName: String,
    exporter: FilmchenExporter,
    clipsNotTrashed: Set<String> = emptySet(),
    onTrashClips: (String) -> Unit = {},
    onTrashOriginal: (uri: String) -> Unit = {},
) {
    val running = job is ExportJob.Running
    val isRunning by rememberUpdatedState(running)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !isRunning },
    )
    // A tap on the scrim hides the sheet without asking; while running it comes back.
    LaunchedEffect(running, sheetState.isVisible) {
        if (running && !sheetState.isVisible) sheetState.show()
    }
    ModalBottomSheet(
        onDismissRequest = exporter::dismiss,
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !running),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            when (job) {
                is ExportJob.Choosing -> if (filmchen != null) {
                    Choose(filmchen, all, albumName, exporter)
                } else {
                    LaunchedEffect(Unit) { exporter.dismiss() }
                }
                is ExportJob.Running -> Progress(job, exporter::cancel)
                is ExportJob.Done -> Result(
                    job = job,
                    clipsTrashed = filmchen?.clipsTrashed == true,
                    clipsNotTrashed = job.folder in clipsNotTrashed && filmchen != null && all.canFreeClips(filmchen),
                    onTrashClips = { onTrashClips(job.folder) },
                    onTrashOriginal = onTrashOriginal,
                    onDone = exporter::dismiss,
                )
                is ExportJob.Failed -> Failed(job, exporter::dismiss)
            }
        }
    }
}

@Composable
private fun Choose(filmchen: Filmchen, all: List<Filmchen>, albumName: String, exporter: FilmchenExporter) {
    val context = LocalContext.current
    val dateText = rememberDateText()
    var cuts by rememberSaveable(filmchen.folder) { mutableStateOf(false) }
    val uris = filmchen.clips.map { it.uri }.distinct()
    val infos by produceState<Map<String, ClipInfo?>?>(null, uris) { value = uris.associateWith { probeClip(context, it) } }
    // "Beste" only where a piece is sharper than 1080p and the encoder takes the film's frame; no plan (and no
    // export button) before that is known, so a quick tap never exports 1080p against the remembered choice.
    val best by produceState<BestSide?>(null, infos, filmchen, all) {
        val i = infos ?: return@produceState
        value = BestSide(
            ExportPlan.bestShortSide(filmchen, i)?.takeIf { side ->
                val p = ExportPlan.of(filmchen, false, i, all, side)
                withContext(Dispatchers.Default) { FilmchenExporter.encoderSupports(p.width, p.height) }
            },
        )
    }
    var preferBest by remember { mutableStateOf(exporter.preferBest) }
    val bestSide = best?.side
    val side = bestSide?.takeIf { preferBest } ?: ExportPlan.SHORT_SIDE
    val plans = remember(infos, best, filmchen, all, side) {
        infos?.takeIf { best != null }?.let { i ->
            mapOf(false to ExportPlan.of(filmchen, false, i, all, side), true to ExportPlan.of(filmchen, true, i, all))
        }
    }
    // "Danach Clips löschen": off by default, only for a Filmchen that has own clips to trash (not all needed by a duplicate).
    val canDeleteClips = all.canFreeClips(filmchen)
    var deleteClips by rememberSaveable(filmchen.folder) { mutableStateOf(false) }
    val last = if (cuts) filmchen.cuts else filmchen.film
    val replaced by produceState(emptyList<String>(), last) { value = last?.uris?.let { exporter.existing(it) }.orEmpty() }
    // A film may also be kept beside the new one (#169); the new one then gets " (1)" from the media store. Not for
    // "Für Schnitt-Apps": two sets of 01.mp4 … in one folder would only confuse.
    var replaceOld by rememberSaveable(filmchen.folder) { mutableStateOf(true) }
    val keepOld = !cuts && !replaceOld && replaced.isNotEmpty()
    val plan = plans?.get(cuts)?.let { p -> p.copy(deleteClips = deleteClips && canDeleteClips, replaces = if (keepOld) emptyList() else p.replaces) }

    val start = rememberAskingForNotifications { plan?.let(exporter::start) }

    Title(stringResource(R.string.filmchen_export))
    val film = plans?.get(false)
    Option(
        title = stringResource(R.string.filmchen_export_film),
        supporting = film?.let {
            stringResource(
                R.string.filmchen_export_film_supporting,
                FilmchenLabels.duration(it.totalMs),
                it.format.key,
                albumName,
                it.names.single(),
                resolution(it.shortSide),
            )
        },
        selected = !cuts,
        onClick = { cuts = false },
    )
    if (!cuts && bestSide != null && film != null) {
        Quality(bestSide, preferBest) {
            preferBest = it
            exporter.preferBest = it
        }
        val soft = infos?.let { ExportPlan.softPieces(film, it) } ?: 0
        // The bitrate grows about with the pixels.
        val larger = (film.shortSide * film.shortSide + 540 * 1080) / (1080 * 1080)
        val hint = when {
            !preferBest -> null
            soft > 0 -> pluralStringResource(R.plurals.filmchen_export_soft, soft, soft, larger)
            larger >= 2 -> stringResource(R.string.filmchen_export_larger, larger)
            else -> null
        }
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 72.dp, end = 24.dp, bottom = 4.dp),
            )
        }
    }
    val clips = plans?.get(true)
    Option(
        title = stringResource(R.string.filmchen_export_cuts),
        supporting = clips?.let {
            pluralStringResource(R.plurals.filmchen_export_cuts_supporting, it.pieces.size, it.pieces.size, it.subfolder.orEmpty())
        },
        selected = cuts,
        onClick = { cuts = true },
    )
    if (plan != null && plan.skipped > 0) {
        Note(pluralStringResource(R.plurals.filmchen_export_missing, plan.skipped, plan.skipped), warning = true)
    } else if (plan != null && plan.pieces.isEmpty()) {
        Note(stringResource(R.string.filmchen_export_nothing), warning = true)
    }
    if (last != null && replaced.isNotEmpty()) {
        val day = dateText(Instant.ofEpochMilli(last.at).atZone(ZoneId.systemDefault()).toLocalDate())
        if (cuts) {
            Note(stringResource(R.string.filmchen_export_replaces_cuts, day), warning = false)
        } else {
            Row(
                Modifier.fillMaxWidth().toggleable(replaceOld, role = Role.Checkbox) { replaceOld = it }.padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = replaceOld, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                Text(stringResource(R.string.filmchen_export_replace_film, day), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    if (canDeleteClips) {
        Row(
            Modifier.fillMaxWidth().toggleable(deleteClips, role = Role.Checkbox) { deleteClips = it }.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = deleteClips, onCheckedChange = null, modifier = Modifier.padding(8.dp))
            Text(stringResource(R.string.filmchen_export_delete_clips), style = MaterialTheme.typography.bodyLarge)
        }
    }
    Buttons {
        TextButton(onClick = exporter::dismiss) { Text(stringResource(R.string.filmchen_cancel)) }
        Button(onClick = start, enabled = plan != null && plan.pieces.isNotEmpty() && plan.skipped == 0) {
            Text(stringResource(R.string.filmchen_export))
        }
    }
}

/**
 * Runs [start] of an export after asking for the permission of its notification, where that is still missing. With or
 * without it: the export runs, the notification only shows if allowed.
 */
@Composable
internal fun rememberAskingForNotifications(start: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { start() }
    return {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            start()
        }
    }
}

/** [side] of "Beste", null = no choice (1080p is the best, or the encoder cannot do more). */
private data class BestSide(val side: Int?)

/** 1080p or "Beste" for the film, under its option. */
@Composable
private fun Quality(best: Int, preferBest: Boolean, onChange: (Boolean) -> Unit) {
    val labels = listOf(stringResource(R.string.filmchen_export_quality_share), stringResource(R.string.filmchen_export_quality_best, resolution(best)))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 72.dp, end = 24.dp, bottom = 8.dp)) {
        labels.forEachIndexed { index, label ->
            val selected = (index == 1) == preferBest
            SegmentedButton(
                selected = selected,
                onClick = { onChange(index == 1) },
                shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                icon = {},
            ) { Text(label, maxLines = 1) }
        }
    }
}

/** "1080p", "1440p", "4K". */
private fun resolution(shortSide: Int) = if (shortSide >= ExportPlan.MAX_SHORT_SIDE) "4K" else "${shortSide}p"

@Composable
private fun Progress(job: ExportJob.Running, onCancel: () -> Unit) {
    val plan = job.plan
    Title(stringResource(job.titleRes))
    LinearProgressIndicator(progress = { job.fraction }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        val style = MaterialTheme.typography.bodyMedium
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Text(stringResource(R.string.filmchen_export_piece, job.piece, plan.pieces.size), style = style, color = color)
        Text(stringResource(R.string.filmchen_export_percent, (job.fraction * 100).toInt()), style = style, color = color)
    }
    Text(
        stringResource(R.string.filmchen_export_running_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
    )
    Buttons { FilledTonalButton(onClick = onCancel) { Text(stringResource(R.string.filmchen_cancel)) } }
}

@Composable
private fun Result(
    job: ExportJob.Done,
    clipsTrashed: Boolean,
    clipsNotTrashed: Boolean,
    onTrashClips: () -> Unit,
    onTrashOriginal: (String) -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val plan = job.plan
    val original = plan.video?.source?.uri.takeIf { job.originalKept }
    Title(stringResource(job.titleRes))
    Text(
        if (plan.cuts) {
            stringResource(R.string.filmchen_export_done_cuts_detail, job.names.first(), job.names.last(), plan.subfolder.orEmpty())
        } else {
            job.names.single() + " · " + FilmchenLabels.duration(plan.totalMs)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
    )
    if (original != null) {
        Note(
            stringResource(if (job.originalTrashed) R.string.filmchen_video_original_trashed else R.string.filmchen_video_original_kept),
            warning = !job.originalTrashed,
        )
    }
    if (plan.deleteClips && clipsTrashed) {
        Note(stringResource(R.string.filmchen_export_done_clips_deleted), warning = false)
    } else if (plan.deleteClips && clipsNotTrashed) {
        Note(stringResource(R.string.filmchen_clips_not_trashed), warning = true)
    }
    Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val first = job.uris.first()
        if (!plan.cuts) {
            FilledTonalButton(onClick = { context.open(Intent(Intent.ACTION_SEND).setType(MIME).putExtra(Intent.EXTRA_STREAM, first.toUri()), chooser = true) }) {
                Text(stringResource(R.string.filmchen_export_share))
            }
        }
        FilledTonalButton(onClick = { context.open(Intent(Intent.ACTION_VIEW).setDataAndType(first.toUri(), MIME), chooser = false) }) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.filmchen_export_view))
        }
    }
    Buttons {
        if (original != null && !job.originalTrashed) {
            FilledTonalButton(onClick = { onTrashOriginal(original) }) { Text(stringResource(R.string.filmchen_video_trash_original)) }
        }
        if (plan.deleteClips && clipsNotTrashed) {
            FilledTonalButton(onClick = onTrashClips) { Text(stringResource(R.string.filmchen_export_delete_clips_now)) }
        }
        Button(onClick = onDone) { Text(stringResource(R.string.filmchen_export_done)) }
    }
}

@Composable
private fun Failed(job: ExportJob.Failed, onDone: () -> Unit) {
    Title(stringResource(if (job.video) R.string.filmchen_video_failed else R.string.filmchen_export_failed))
    val reason = when {
        job.noSpace -> R.string.filmchen_export_failed_space
        job.analysisFailed -> R.string.filmchen_export_failed_analysis
        else -> R.string.filmchen_export_failed_text
    }
    Note(stringResource(reason), warning = true)
    Buttons { Button(onClick = onDone) { Text(stringResource(R.string.filmchen_export_done)) } }
}

@Composable
private fun Title(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
}

@Composable
internal fun Option(title: String, supporting: String?, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = supporting?.let { { Text(it) } },
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        // On the sheet's own colour, not the list's.
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
    )
}

@Composable
private fun Note(text: String, warning: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (warning) {
                Icon(
                    painterResource(R.drawable.ic_warning),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(end = 10.dp).size(20.dp),
                )
            }
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Buttons(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) { content() }
}

private fun Context.open(intent: Intent, chooser: Boolean) {
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(if (chooser) Intent.createChooser(intent, null) else intent)
    } catch (_: ActivityNotFoundException) {
        // no app for videos
    }
}

private const val MIME = "video/mp4"
