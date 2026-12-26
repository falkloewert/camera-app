package de.falkloewert.cameraapp.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** A place on the screen whose pill lives on when another screen draws it: camera and guided series (#374). */
enum class PillPlace { ABOVE_SHUTTER, DOCK_END }

/** The size of the pill at each [PillPlace], so the next screen's pill grows out of it. Provided once around the screens. */
class PillPlaces {
    internal class Slot { var holders = 0; var size = IntSize.Zero }
    private val slots = mutableMapOf<PillPlace, Slot>()
    internal fun slot(place: PillPlace) = slots.getOrPut(place, ::Slot)
}

val LocalPillPlaces = staticCompositionLocalOf<PillPlaces?> { null }

/** One content of the pill; the [share]s of all of them always add up to 1. */
private class PillFace<T>(val key: Any, value: T, share: Float) {
    var value by mutableStateOf(value)
    val share = Animatable(share)
}

/** Size of a pill between its contents: every one counts by its share, what is missing to 1 by [from]. */
internal fun morphSize(sizes: List<Pair<IntSize, Float>>, from: IntSize?): IntSize {
    val rest = if (from == null) 0f else (1f - sizes.sumOf { it.second.toDouble() }.toFloat()).coerceAtLeast(0f)
    val start = from ?: IntSize.Zero
    return IntSize(
        (sizes.sumOf { (size, share) -> (size.width * share).toDouble() } + start.width * rest).roundToInt(),
        (sizes.sumOf { (size, share) -> (size.height * share).toDouble() } + start.height * rest).roundToInt(),
    )
}

/**
 * One pill that turns into whatever [target] is (#374): its surface stays and glides to the new width while the contents
 * cross-fade inside, cut off at its round ends. A change halfway starts from what is on screen. Contents bring no
 * background and are told apart by [keyOf]; a new value under the same key only updates. A content may change its own
 * width (the zoom wheel), the pill follows. Contents may draw above the pill (the wheel's badge), not beside or below.
 * Coming and going is up to [FadeAway] around it.
 */
@Composable
fun <T : Any> MorphPill(
    target: T,
    color: Color,
    modifier: Modifier = Modifier,
    keyOf: (T) -> Any = { it },
    place: PillPlace? = null,
    content: @Composable (T) -> Unit,
) {
    val places = LocalPillPlaces.current
    val slot = remember(places, place) { place?.let { places?.slot(it) } }
    // Still held while this one is composed for the first time: the other screen leaves in this very frame.
    val from = remember { slot?.takeIf { it.holders > 0 }?.size }
    DisposableEffect(slot) {
        slot?.let { it.holders++ }
        onDispose { slot?.let { it.holders-- } }
    }
    val circle = remember { PillCircle() }
    val faces = remember { mutableStateListOf<PillFace<T>>() }
    val targetKey = keyOf(target)
    val current = faces.firstOrNull { it.key == targetKey }
        ?: PillFace(targetKey, target, if (faces.isEmpty() && from == null) 1f else 0f).also { faces += it }
    current.value = target
    LaunchedEffect(current) {
        coroutineScope {
            // All from where they stand with one curve, so the shares keep adding up to 1.
            faces.toList().forEach { face ->
                launch { face.share.animateTo(if (face === current) 1f else 0f, tween(FADE_MS, easing = SLIDE_EASING)) }
            }
        }
        faces.removeAll { it !== current }
    }
    Layout(
        content = {
            faces.forEach { face ->
                key(face.key) {
                    Box(Modifier.layoutId(face).fadeAlpha { face.share.value }) {
                        CompositionLocalProvider(LocalPillCircle provides PillCircleUse(circle, live = face === current)) {
                            Locked(face !== current) { content(face.value) }
                        }
                    }
                }
            }
        },
        modifier = modifier.pillSurface(color),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val shown = measurables.map { it.layoutId as PillFace<*> to it.measure(loose) }
        val size = morphSize(shown.map { (face, placeable) -> IntSize(placeable.width, placeable.height) to face.share.value }, from)
        slot?.size = size
        layout(size.width, size.height) {
            shown.forEach { (face, placeable) ->
                // The coming one on top, it takes the taps.
                placeable.place((size.width - placeable.width) / 2, (size.height - placeable.height) / 2, if (face === current) 1f else 0f)
            }
        }
    }
}

private const val FAR = 10_000f

/** The pill's surface; the content is cut off at it, only upwards it may leave. */
private fun Modifier.pillSurface(color: Color) = drawWithCache {
    val radius = CornerRadius(size.minDimension / 2)
    val open = Path().apply {
        addRoundRect(RoundRect(size.toRect(), radius))
        addRect(Rect(-FAR, -FAR, size.width + FAR, 0f))
    }
    onDrawWithContent {
        drawRoundRect(color, cornerRadius = radius)
        clipPath(open) { this@onDrawWithContent.drawContent() }
    }
}
