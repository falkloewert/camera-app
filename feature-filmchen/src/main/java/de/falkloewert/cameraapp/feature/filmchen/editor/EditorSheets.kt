package de.falkloewert.cameraapp.feature.filmchen.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.media.filmchen.FilmFormat
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.feature.filmchen.FilmchenLabels
import de.falkloewert.cameraapp.feature.filmchen.R
import de.falkloewert.cameraapp.feature.filmchen.export.Option

/** "Hinzufügen": clips from the gallery, or filming into this Filmchen right away. */
@Composable
internal fun AddSheet(onGallery: () -> Unit, onCamera: () -> Unit) {
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(R.string.filmchen_editor_add), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        ListItem(
            headlineContent = { Text(stringResource(R.string.filmchen_editor_add_gallery)) },
            supportingContent = { Text(stringResource(R.string.filmchen_editor_add_gallery_text)) },
            leadingContent = { Icon(painterResource(R.drawable.ic_to_gallery), contentDescription = null) },
            modifier = Modifier.clickable(onClick = onGallery),
        )
        ListItem(
            headlineContent = { Text(stringResource(R.string.filmchen_editor_add_camera)) },
            supportingContent = { Text(stringResource(R.string.filmchen_editor_add_camera_text)) },
            leadingContent = { Icon(painterResource(R.drawable.ic_videocam), contentDescription = null) },
            modifier = Modifier.clickable(onClick = onCamera),
        )
    }
}

@Composable
internal fun FormatSheet(current: FilmFormat?, auto: FilmFormat, onPick: (FilmFormat?) -> Unit, single: Boolean = false) {
    val names = mapOf(
        FilmFormat.PORTRAIT to stringResource(R.string.filmchen_format_portrait),
        FilmFormat.LANDSCAPE to stringResource(R.string.filmchen_format_landscape),
        FilmFormat.SQUARE to stringResource(R.string.filmchen_format_square),
    )
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(if (single) R.string.filmchen_video_format_title else R.string.filmchen_editor_format_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            stringResource(if (single) R.string.filmchen_video_format_text else R.string.filmchen_editor_format_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        if (single) {
            Option(stringResource(R.string.filmchen_video_format_original), null, current == null) { onPick(null) }
        } else {
            Option(stringResource(R.string.filmchen_editor_format_auto_option), stringResource(R.string.filmchen_editor_format_auto_supporting, names.getValue(auto)), current == null) { onPick(null) }
        }
        FilmFormat.entries.forEach { Option(names.getValue(it), null, current == it) { onPick(it) } }
    }
}

@Composable
internal fun RemovedSheet(f: Filmchen, missing: Set<String>, media: EditorMedia, onBringBack: (String) -> Unit) {
    val density = LocalDensity.current
    Column(Modifier.padding(bottom = 24.dp)) {
        Text(stringResource(R.string.filmchen_editor_removed, f.removed.size), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        Text(
            stringResource(R.string.filmchen_editor_removed_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        LazyColumn {
            items(f.removed, key = { it.piece.id }) { r ->
                val p = r.piece
                val gone = p.uri in missing
                val thumb by produceState<Bitmap?>(null, p.uri, p.startMs) {
                    value = if (gone) null else media.thumb(p.uri, p.startMs, with(density) { 48.dp.roundToPx() })
                }
                ListItem(
                    headlineContent = {
                        Text(if (gone) stringResource(R.string.filmchen_editor_missing) else FilmchenLabels.duration(p.filmMs))
                    },
                    supportingContent = {
                        if (!gone) {
                            Text(
                                if (p.photo) {
                                    stringResource(R.string.filmchen_editor_photo_piece, FilmchenLabels.seconds(p.lengthMs))
                                } else {
                                    stringResource(R.string.filmchen_editor_piece_range, FilmchenLabels.precise(p.startMs), FilmchenLabels.precise(p.outMs))
                                },
                            )
                        }
                    },
                    leadingContent = {
                        Box(Modifier.size(48.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            thumb?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                ?: Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingContent = {
                        FilledTonalButton(onClick = { onBringBack(p.id) }) { Text(stringResource(R.string.filmchen_editor_bring_back)) }
                    },
                )
            }
        }
    }
}
