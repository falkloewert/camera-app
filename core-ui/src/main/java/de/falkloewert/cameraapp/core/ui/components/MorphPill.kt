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

/**
 * What the pill at each [PillPlace] shows right now, so the next screen's pill carries on from there: the old content
 * fades out in it, the white circle glides on. Provided once around the screens.
 */
class PillPlaces {
    internal class Slot {
        var faces: List<PillFace>? = null
        var circle: PillCircle? = null
    }

    private val slots = mutableMapOf<PillPlace, Slot>()
    internal fun slot(place: PillPlace) = slots.getOrPut(place, ::Slot)

    /** While a screen is composed for the first time: another one still stands and leaves in this very frame. */
    internal val changing: Boolean get() = slots.values.any { it.faces != null }
}

val LocalPillPlaces = staticCompositionLocalOf<PillPlaces?> { null }

/** For what only one of the two screens has: it fades in when the other hands over, instead of popping up. */
@Composable
fun Modifier.fadeInOnChange(): Modifier {
    val places = LocalPillPlaces.current
    val alpha = remember { Animatable(if (places?.changing == true) 0f else 1f) }
    LaunchedEffect(alpha) { alpha.animateTo(1f, tween(FADE_MS)) }
    return fadeAlpha { alpha.value }
}

/** One content of the pill; the [share]s of all of them always add up to 1. */
internal class PillFace(val key: Any, value: Any, content: @Composable (Any) -> Unit, share: Float) {
    /**
     * The last one it was given: a leaving content stands still, also on the next screen. Kept beside [content], not
     * captured in it: Compose updates a composable lambda in place, the leaving face would show the new value at once.
     */
    var value by mutableStateOf(value)
    var content by mutableStateOf(content)
    val share = Animatable(share)
}

/** Size of a pill between its contents: every one counts by its share. */
internal fun morphSize(sizes: List<Pair<IntSize, Float>>): IntSize = IntSize(
    sizes.sumOf { (size, share) -> (size.width * share).toDouble() }.roundToInt(),
    sizes.sumOf { (size, share) -> (size.height * share).toDouble() }.roundToInt(),
)

/**
 * One pill that turns into whatever [target] is (#374): its surface stays and glides to the new width while the contents
 * cross-fade inside, cut off at its round ends. A change halfway starts from what is on screen. Contents bring no
 * background and are told apart by [keyOf]; a new value under the same key only updates. A content may change its own
 * width (the zoom wheel), the pill follows. Contents may draw above the pill (the wheel's badge), not beside or below.
 * At a [place] it carries on from the pill of the screen before. Coming and going is up to [FadeAway] around it.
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
    val faces = remember { mutableStateListOf<PillFace>().apply { slot?.faces?.let(::addAll) } }
    val circle = remember { slot?.circle ?: PillCircle() }
    // The leaving screen's effect ends before the new one's starts.
    DisposableEffect(slot) {
        slot?.faces = faces
        slot?.circle = circle
        onDispose {
            if (slot?.faces === faces) {
                slot.faces = null
                slot.circle = null
            }
        }
    }
    val targetKey = keyOf(target)
    // Every face gets its own value back, so the type fits. Casting [content] itself crashes: composables have another arity.
    @Suppress("UNCHECKED_CAST")
    val shown: @Composable (Any) -> Unit = { content(it as T) }
    val current = faces.firstOrNull { it.key == targetKey }
        ?: PillFace(targetKey, target, shown, if (faces.isEmpty()) 1f else 0f).also { faces += it }
    current.value = target
    current.content = shown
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
                            Locked(face !== current) { face.content(face.value) }
                        }
                    }
                }
            }
        },
        modifier = modifier.pillSurface(color),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val measured = measurables.map { it.layoutId as PillFace to it.measure(loose) }
        val size = morphSize(measured.map { (face, placeable) -> IntSize(placeable.width, placeable.height) to face.share.value })
        layout(size.width, size.height) {
            measured.forEach { (face, placeable) ->
                // The coming one on top, it takes the taps.
                placeable.place((size.width - placeable.width) / 2, (size.height - placeable.height) / 2, if (face === current) 1f else 0f)
            }
        }
    }
}

private const val FAR = 10_000f

/** A pill's surface in [color], also for a wheel pill that stands alone; the content is cut off at it, only upwards it may leave. */
fun Modifier.pillSurface(color: Color) = drawWithCache {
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
