package de.falkloewert.cameraapp.v2

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.LOCKED_ALPHA
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
import de.falkloewert.cameraapp.core.ui.components.TAP_MS
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal class ProPanelState(initial: Control = Control.PRO_BRIGHTNESS) {
    var selected by mutableStateOf(initial)
    var confirming by mutableStateOf(false)
    var resetBounds = Rect.Zero

    fun tapReset(onReset: () -> Unit) {
        if (confirming) onReset()
        confirming = !confirming
    }
}

/** Cancel confirmation before a child consumes the tap. Focus, shutter and scrolling still receive it. */
internal fun Modifier.observeProReset(panel: ProPanelState?): Modifier {
    if (panel == null) return this
    return pointerInput(panel) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position !in panel.resetBounds) panel.confirming = false
        }
    }
}

@Composable
internal fun ProInfo(
    viewModel: CameraViewModel,
    open: Boolean,
    nightSession: Boolean,
    progress: State<Float>,
    barHeight: Dp,
    onLine: (Boolean) -> Unit,
) {
    val reading = if (open) viewModel.previewReading.collectAsStateWithLifecycle(initialValue = null).value else null
    // The night extension reports no frame values; the line stays and says so instead of vanishing (Falk 2026-12-19).
    val nightNote = stringResource(R.string.pro_info_night)
    val line = remember(reading, open && nightSession) {
        reading?.infoLine()?.takeIf(String::isNotBlank) ?: nightNote.takeIf { open && nightSession }
    }
    var last by remember { mutableStateOf(line) }
    if (line != null) last = line
    val latestOnLine by rememberUpdatedState(onLine)
    LaunchedEffect(line != null) { latestOnLine(line != null) }
    val shown = last ?: return
    if (line != null || progress.value > 0f) {
        Box(
            Modifier.fillMaxWidth().height(barHeight).background(overlayContainer()),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                shown, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md),
                textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Why a tile is ruled out: astro names itself, everything else (night mode, auto night running in photo) is night. */
@StringRes
internal fun unavailableReason(mode: ScreenMode): Int =
    if (mode.astro) R.string.pro_astro_unavailable else R.string.pro_night_unavailable

private fun Control.tileLabel() = when (this) {
    Control.PRO_BRIGHTNESS -> R.string.focus_brightness
    Control.PRO_WARMTH -> R.string.pro_warmth
    Control.PRO_FOCUS -> R.string.pro_focus
    Control.PRO_ISO -> R.string.pro_iso
    Control.PRO_SHUTTER -> R.string.pro_time
    Control.PRO_NIGHT -> R.string.night_mode
    Control.PRO_SPEED -> R.string.pro_speed
    Control.PRO_RECORD_TIME -> R.string.pro_record_time
    Control.PRO_CLIP_LENGTH -> R.string.pro_clip_length
    else -> error("No tile for $this")
}

@DrawableRes
private fun Control.tileIcon(mode: ScreenMode): Int? = when (this) {
    Control.PRO_BRIGHTNESS -> R.drawable.ic_brightness
    Control.PRO_WARMTH -> R.drawable.ic_warmth
    Control.PRO_FOCUS -> R.drawable.ic_focus
    Control.PRO_ISO -> null
    Control.PRO_SHUTTER -> R.drawable.ic_shutter_speed
    Control.PRO_NIGHT -> R.drawable.ic_night
    Control.PRO_SPEED -> speedModeIcon(mode)
    // Always their value, see [TileText].
    Control.PRO_RECORD_TIME, Control.PRO_CLIP_LENGTH -> null
    else -> error("No tile for $this")
}

/** Stands in a tile instead of a symbol. [over] is a small word above it: nobody set the value, it follows its neighbours. */
@Immutable
private data class TileText(val text: String, val over: String? = null)

/** One tile of a sheet: symbol (or [text]) and [label]. */
@Composable
private fun Tile(
    @DrawableRes icon: Int?, label: String, active: Boolean, angle: State<Float>, modifier: Modifier = Modifier, text: TileText? = null,
) {
    Column(modifier.widthIn(min = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TileIcon(icon, text, active, angle)
        Text(
            label, Modifier.padding(top = CameraSpacing.Xs),
            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall, maxLines = 1,
        )
    }
}

@Composable
private fun TileIcon(@DrawableRes icon: Int?, text: TileText?, active: Boolean, angle: State<Float>) {
    val colors = MaterialTheme.colorScheme
    val glyph by animateColorAsState(if (active) CameraChromeColors.cameraOnAccent else colors.onSurface, tween(TAP_MS), label = "tileGlyph")
    val fill by animateColorAsState(if (active) colors.primary else colors.surfaceContainer, tween(TAP_MS), label = "tileFill")
    Box(
        Modifier.size(56.dp).background(fill, MaterialTheme.shapes.large),
        contentAlignment = Alignment.Center,
    ) {
        val rotate = Modifier.graphicsLayer { rotationZ = angle.value }
        if (text != null) {
            Column(
                Modifier.wrapContentWidth(unbounded = true).graphicsLayer {
                    rotationZ = angle.value
                    val fit = if (size.width > 0f) (TILE_TEXT.toPx() / size.width).coerceAtMost(1f) else 1f
                    scaleX = fit
                    scaleY = fit
                },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val color = if (text.over != null) glyph.copy(alpha = 0.7f) else glyph
                FadeAway(text.over, slide = Orientation.Vertical) {
                    Text(it, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
                Text(text.text, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            }
        } else if (icon != null) {
            Icon(painterResource(icon), null, rotate, tint = glyph)
        }
    }
}

private val SheetCorner = 24.dp

/** Widest a value may get in its 56 dp tile, a wider one shrinks. */
private val TILE_TEXT = 48.dp

/** Stroke just the lip and its two arcs, leaving the sides and navigation area black. */
private fun Modifier.sheetSurface() = clip(RoundedCornerShape(topStart = SheetCorner, topEnd = SheetCorner))
    .background(CameraChromeColors.cameraChromeBackground)
    .drawWithCache {
        val width = 1.dp.toPx()
        val radius = SheetCorner.toPx()
        val inset = width / 2
        val stroke = Stroke(width)
        val ink = CameraChromeColors.primaryGlyph.copy(alpha = 0.15f)
        onDrawWithContent {
            drawContent()
            clipRect(bottom = radius) {
                drawRoundRect(
                    ink, Offset(inset, inset), Size(size.width - width, 2 * radius - width),
                    CornerRadius(radius - inset), style = stroke,
                )
            }
        }
    }

/** The sheet itself: surface, grip and closing by a tap beside the tiles. */
@Composable
private fun ProSheet(onClose: () -> Unit, tiles: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().sheetSurface()
            .pointerInput(Unit) { detectTapGestures { onClose() } },
    ) {
        val close = stringResource(R.string.pro_close)
        Box(
            Modifier.fillMaxWidth().height(CameraSpacing.MinTouchTarget).testTag("PRO_HANDLE")
                .semantics { dismiss(close) { onClose(); true } },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(36.dp, 3.dp).background(MaterialTheme.colorScheme.outline, CircleShape)) }
        tiles()
    }
}

/** Sheet of „Pano/360°“ (#335): one tile per kind this camera can take, a tap changes it at once and the sheet stays. */
@Composable
internal fun PanoSheet(kinds: List<ScreenMode>, chosen: ScreenMode, angle: State<Float>, onChoose: (ScreenMode) -> Unit, onClose: () -> Unit) {
    ProSheet(onClose) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = CameraSpacing.Md).selectableGroup().testTag(Control.PANO_KIND.name),
            horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Md),
        ) {
            kinds.forEach { kind ->
                val active = kind == chosen
                Tile(
                    kind.kindIcon(), ControlMap.entry(kind).label, active, angle,
                    Modifier.testTag("${Control.PANO_KIND.name}_${kind.name}")
                        .selectable(active, role = Role.RadioButton) { if (!active) onChoose(kind) },
                )
            }
        }
    }
}

@DrawableRes
internal fun ScreenMode.kindIcon(): Int = when (this) {
    ScreenMode.SPHERE -> R.drawable.ic_sphere
    ScreenMode.SWEEP -> R.drawable.ic_sweep
    else -> R.drawable.ic_panorama
}

/** Every tile the sheet may show, in its order. */
private val sheetTiles = listOf(Control.PRO_NIGHT) + LapseDial.entries.map { it.tile } + proTiles

@Composable
internal fun ProPanel(
    panel: ProPanelState,
    state: CameraScreenState,
    active: Control?,
    angle: State<Float>,
    onClose: () -> Unit,
    onReset: () -> Unit,
    onHint: (String) -> Unit,
) {
    // A rebind takes the values away for a moment; the tiles wait for it instead of turning grey and back.
    var settled by remember { mutableStateOf(state) }
    if (!state.isBinding) settled = state
    // The recording or a countdown takes the choice away while the sheet still slides down.
    var lapse by remember { mutableStateOf(state.lapse) }
    state.lapse?.let { lapse = it }
    val changed = settled.adjustmentBadge != null
    val entry = ControlMap.entry(settled.screenMode)
    val nightSession = settled.screenMode == ScreenMode.NIGHT || settled.screenMode == ScreenMode.ASTRO || settled.nightShutter
    // The night tile appears while auto night is on, in night mode, and stays while it is the open tile (#218).
    val nightTile = state.nightChoice != null || panel.selected == Control.PRO_NIGHT
    val tiles = sheetTiles.filter {
        (it in entry.controls || it in entry.upcoming || it in entry.unavailable) && (it != Control.PRO_NIGHT || nightTile)
    }
    val showReset = changed && Control.PRO_RESET in entry.controls
    val inset by animateDpAsState(if (showReset) 72.dp else CameraSpacing.Md, tween(FADE_MS), label = "resetInset")
    ProSheet(onClose) {
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = inset)) {
                // Every tile brings its own gap, so one that comes or goes slides its neighbours along.
                sheetTiles.forEach { place ->
                    FadeAway(place.takeIf { it in tiles }, slide = Orientation.Horizontal) { tile ->
                        val unavailable = tile in entry.unavailable || (tile == Control.PRO_WARMTH && nightSession)
                        val enabled = tile == Control.PRO_NIGHT || LapseDial.of(tile) != null || (!unavailable && settled.ruler(tile) != null)
                        val hint = stringResource(
                            when {
                                unavailable -> unavailableReason(settled.screenMode)
                                tile in entry.upcoming -> R.string.pro_soon
                                else -> R.string.pro_unsupported
                            },
                        )
                        val current = active == tile
                        val tileAlpha = animateFloatAsState(if (enabled) 1f else LOCKED_ALPHA, tween(FADE_MS), label = "tile")
                        // All three as one sum, so the speed shows its number too.
                        val dial = LapseDial.of(tile).takeIf { settled.screenMode == ScreenMode.TIME_LAPSE }
                        val sum = lapse
                        val text = when {
                            dial != null && sum != null -> TileText(sum.tileText(dial), over = stringResource(R.string.time_lapse_auto).takeIf { sum.calculated(dial) })
                            tile == Control.PRO_ISO -> TileText(stringResource(R.string.pro_iso))
                            else -> null
                        }
                        val spoken = if (dial == null || sum == null) null else sum.spoken(dial)
                        Tile(
                            tile.tileIcon(settled.screenMode), stringResource(tile.tileLabel()), current, angle,
                            Modifier
                                .padding(end = CameraSpacing.Md)
                                .graphicsLayer { alpha = tileAlpha.value }.testTag(tile.name)
                                .semantics {
                                    selected = current
                                    if (!enabled) stateDescription = hint else if (spoken != null) stateDescription = spoken
                                }
                                .clickable(role = Role.Button) { if (enabled) panel.selected = tile else onHint(hint) },
                            text,
                        )
                    }
                }
            }
            FadeAway(panel.takeIf { showReset }, Modifier.padding(CameraSpacing.Sm, CameraSpacing.Xs)) {
                ConfirmReset(it, onReset)
            }
        }
    }
}

@Composable
private fun ConfirmReset(panel: ProPanelState, onReset: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(panel.confirming) {
        if (panel.confirming) {
            delay(3_000)
            panel.confirming = false
        }
    }
    val confirm = panel.confirming
    Row(
        Modifier.onGloballyPositioned { panel.resetBounds = it.boundsInRoot() }
            .clip(CircleShape).background(colors.onError).testTag(Control.PRO_RESET.name)
            .clickable(role = Role.Button) { panel.tapReset(onReset) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(CameraSpacing.MinTouchTarget), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_reset), if (confirm) null else stringResource(R.string.pro_reset_all), tint = colors.error)
        }
        FadeAway(true.takeIf { confirm }, slide = Orientation.Horizontal) {
            Text(
                stringResource(R.string.pro_confirm), Modifier.padding(end = CameraSpacing.Md),
                color = colors.error, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
        }
    }
}

/** The ruler's value and, off neutral, the way back to it; the pill around it follows its width. */
@Composable
internal fun ProRulerValue(ruler: ShutterPill.Ruler, onReset: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val neutral = ruler.value.step == 0
    // The reset button already supplies the trailing space around its glyph.
    val valueEnd by animateDpAsState(
        if (neutral) CameraSpacing.Md else 0.dp,
        tween(FADE_MS, easing = SLIDE_EASING),
        label = "valueEnd",
    )
    // At least round: a bare "0" would stand taller than wide.
    Row(
        Modifier.height(CameraSpacing.MinTouchTarget).widthIn(min = CameraSpacing.MinTouchTarget),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            ruler.text,
            Modifier.padding(start = CameraSpacing.Md, end = valueEnd)
                .animateContentSize(tween(FADE_MS, easing = SLIDE_EASING), Alignment.Center),
            style = MaterialTheme.typography.labelLarge, color = colors.primary, maxLines = 1, softWrap = false,
        )
        FadeAway(true.takeIf { !neutral }, slide = Orientation.Horizontal) {
            IconButton(onClick = onReset, modifier = Modifier.testTag("PRO_RESET_ONE")) {
                Icon(painterResource(R.drawable.ic_reset), stringResource(R.string.pro_reset), tint = colors.primary)
            }
        }
    }
}

/** Follows the finger closely and glides over a whole reset or to the other slider's value; no bounce. */
private val RulerSpring = spring<Float>(stiffness = 3_000f)

@Composable
internal fun ProRuler(ruler: ShutterPill.Ruler, onStep: (Int) -> Unit) {
    val view = LocalView.current
    val value = ruler.value
    val label = stringResource(value.control.tileLabel())
    val latest by rememberUpdatedState(value)
    val change by rememberUpdatedState(onStep)
    fun set(step: Int) {
        change(step.coerceIn(latest.min, latest.max))
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    // Under the finger the scale stands between two steps; let go it glides to the one that counts.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val position = animateFloatAsState(dragged ?: value.step.toFloat(), RulerSpring, label = "ruler")
    val min = animateFloatAsState(value.min.toFloat(), RulerSpring, label = "rulerMin")
    val max = animateFloatAsState(value.max.toFloat(), RulerSpring, label = "rulerMax")
    Row(
        Modifier.width(288.dp).height(CameraSpacing.MinTouchTarget).testTag(Control.PRO_RULER.name),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton("−", R.string.pro_less, value.step > value.min) { set(value.step - 1) }
        val ink = MaterialTheme.colorScheme.primary
        Canvas(
            Modifier.weight(1f).fillMaxHeight().semantics {
                contentDescription = label
                stateDescription = ruler.text
                progressBarRangeInfo = ProgressBarRangeInfo(value.step.toFloat(), value.min.toFloat()..value.max.toFloat(), value.max - value.min - 1)
                setProgress { set(it.roundToInt()); true }
            }.pointerInput(value.control, value.min, value.max) {
                var start = latest
                var last = start.step
                var delta = 0f
                try {
                    detectHorizontalDragGestures(
                        onDragStart = { start = latest; last = start.step; delta = 0f },
                        onDragEnd = { dragged = null },
                        onDragCancel = { dragged = null },
                    ) { _, dx ->
                        delta -= dx / 8.dp.toPx()
                        dragged = start.dragTo(delta)
                        val step = start.drag(delta)
                        if (step != last) {
                            set(step)
                            last = step
                        }
                    }
                } finally {
                    dragged = null
                }
            },
        ) {
            val spacing = 8.dp.toPx()
            val at = position.value
            for (i in floor(min.value).toInt()..ceil(max.value).toInt()) {
                val x = center.x + (i - at) * spacing
                if (x !in 0f..size.width) continue
                // A stroke fades under the pointer and at an end that is just moving to another range.
                val shown = minOf(abs(i - at), i - min.value + 1f, max.value - i + 1f).coerceIn(0f, 1f)
                val half = if (i % 4 == 0) 7.dp.toPx() else 4.dp.toPx()
                drawLine(ink.copy(alpha = (if (i == 0) 1f else 0.6f) * shown), Offset(x, center.y - half), Offset(x, center.y + half),
                    if (i == 0) 2.dp.toPx() else 1.dp.toPx())
            }
            drawLine(ink, center.copy(y = center.y - 8.dp.toPx()), center.copy(y = center.y + 8.dp.toPx()), 4.dp.toPx())
        }
        StepButton("+", R.string.pro_more, value.step < value.max) { set(value.step + 1) }
    }
}

@Composable
private fun StepButton(symbol: String, description: Int, enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(description)
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Text(symbol, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else LOCKED_ALPHA))
    }
}
