package de.falkloewert.cameraapp.feature.filmchen.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import de.falkloewert.cameraapp.core.media.filmchen.Filmchen
import de.falkloewert.cameraapp.core.media.filmchen.FilmchenClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Stabilisieren" off and on (#291): for the piece [comparable] the picture the player does not play lies in a
 * [CompareLayer]. Returns the compared piece and its layers.
 */
@Composable
internal fun PreviewState.compareLayers(
    comparable: String?,
    f: Filmchen,
    missing: Set<String>,
    stabilized: StabilizedPreviews,
    scope: CoroutineScope,
): Pair<FilmchenClip?, List<CompareLayer>> {
    val comparing = compare
    val compared = f.clips.firstOrNull { it.id == comparing?.pieceId && !it.photo }
    // What is in sight: the original while the stabilized picture is still being made.
    val comparedOn = compared != null && compared.stabilize && stabilized.of(compared) != null
    val open = comparing != null && comparing.pieceId == comparable
    val brokenLayers = remember(compare?.pieceId, open) { mutableStateListOf<Boolean>() }
    val layers = comparing?.let { c ->
        // Selected: the other picture. No longer: only what covers the player until it shows the chosen one itself.
        (if (open) listOf(false, true) else listOf(comparedOn)).mapNotNull { on ->
            val copy = if (on) compared?.let(stabilized::of) else null
            // Without a copy there is nothing to compare, and no second decoder.
            if (compared == null || compared.uri in missing || on in brokenLayers || stabilized.of(compared) == null) return@mapNotNull null
            if (on == c.on && c.leftAt == null) return@mapNotNull null
            CompareLayer(on, videoItem(compared, copy), visible = on == comparedOn) {
                brokenLayers += on
                if (copy != null) scope.launch(Dispatchers.IO) { if (!copy.file.exists()) withContext(Dispatchers.Main) { stabilized.lost(copy.file) } }
            }
        }
    }.orEmpty()
    LaunchedEffect(comparable) {
        val p = f.clips.firstOrNull { it.id == comparable } ?: return@LaunchedEffect
        // Selected again while it still plays: the player has not moved to the chosen picture yet, go on comparing.
        if (compare?.pieceId == p.id && compare?.leftAt == null) return@LaunchedEffect
        compare = Compare(p.id, p.stabilize && stabilized.of(p) != null)
    }
    LaunchedEffect(comparing, compared == null, comparedOn, open, playing, brokenLayers.size) {
        // The one [compared] belongs to, not the state: selecting sets a new one in the same frame.
        val c = comparing ?: return@LaunchedEffect
        when {
            compared == null -> compare = null
            c.leftAt != null -> {}
            // No decoder left for the layer: the player loads the picture itself.
            comparedOn != c.on && comparedOn in brokenLayers -> compare = c.copy(on = comparedOn)
            open -> {}
            comparedOn == c.on -> compare = null
            // Loading would interrupt the sound, so it waits for the next pause.
            !playing -> compare = c.copy(leftAt = playlistNo)
        }
    }
    return compared to layers
}
