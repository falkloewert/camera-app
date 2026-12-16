package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.filmchen.FilmchenButton
import de.falkloewert.cameraapp.feature.filmchen.FilmchenState
import kotlinx.coroutines.delay

/**
 * The rail top right (#125, like Snapchat): light, night, dual, Filmchen and timer as symbols, the grid behind the
 * arrow; opened, every button carries its name. [filmchen] null hides the Filmchen button (recording, not loaded).
 */
@Composable
internal fun Rail(
    rail: RailState,
    filmchen: FilmchenState?,
    glyphAngle: State<Float>,
    onLight: () -> Unit,
    onNight: () -> Unit,
    onDual: () -> Unit,
    onOpenFilmchen: () -> Unit,
    onFilmchenBounds: (Rect) -> Unit,
    onTimer: (Int) -> Unit,
    onGrid: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(rail.hasMore) { if (!rail.hasMore) open = false }
    // The timer capsule (#136); it goes with the timer, e.g. when a recording starts.
    // ponytail: a tap beside the capsule leaves it open; close it on a viewfinder tap if that bothers in use.
    var picking by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(rail.timer == null) { if (rail.timer == null) picking = false }
    // A locked button (#160) explains itself for a while; gone with the lock, e.g. when a countdown starts.
    var hint by remember { mutableStateOf<Control?>(null) }
    // Each tap counts, so a second tap shows the reason for the full time again.
    var hintTaps by remember { mutableIntStateOf(0) }
    val lock = rail.locked
    val shownHint = hint?.takeIf { lock?.controls?.contains(it) == true }
    LaunchedEffect(hint, hintTaps) {
        if (hint != null) {
            delay(LOCK_HINT_MS)
            hint = null
        }
    }
    fun slot(control: Control, on: Boolean?) = on?.let { RailSlot(it) } ?: RailSlot(on = false, locked = true).takeIf { lock?.controls?.contains(control) == true }
    val toggle = @Composable { control: Control, icon: Int, label: String, slot: RailSlot, onClick: () -> Unit ->
        RailToggle(
            control, icon, label, slot, open, glyphAngle,
            hint = lock?.takeIf { shownHint == control }?.let { stringResource(lockReason(it.mode), label) },
            onClick = if (slot.locked) {
                {
                    hint = control
                    hintTaps += 1
                }
            } else {
                onClick
            },
        )
    }
    // The arrow turns like the buttons fade, it does not flip.
    val arrowAngle by animateFloatAsState(if (open) 180f else 0f, tween(FADE_MS), label = "arrow")
    Column(modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.End) {
        // Every button fades in and away (Presence.kt), also when a recording or countdown starts. One place per
        // button: a button turning grey only dims, nothing below moves; one that goes closes its gap gliding (§7).
        val lightKind = rail.light ?: lock?.light
        RailPlace(lightKind?.let { kind -> slot(Control.LIGHT, rail.lightOn.takeIf { rail.light != null })?.let { kind to it } }) { (kind, s) ->
            val (icon, label) = when (kind) {
                LightKind.FLASH -> R.drawable.ic_flash to R.string.rail_flash
                LightKind.TORCH -> R.drawable.ic_torch to R.string.rail_torch
                LightKind.RING -> R.drawable.ic_torch to R.string.rail_ring_light
            }
            toggle(Control.LIGHT, icon, stringResource(label), s, onLight)
        }
        // Moon with an A: auto night; whether night runs right now shows the moon in the shutter (#142).
        RailPlace(slot(Control.NIGHT, rail.night)) { s -> toggle(Control.NIGHT, R.drawable.ic_night_auto, stringResource(R.string.night_auto), s, onNight) }
        RailPlace(slot(Control.DUAL, rail.dual)) { s -> toggle(Control.DUAL, R.drawable.ic_dual, stringResource(R.string.mode_dual), s, onDual) }
        RailPlace(filmchen) {
            RailRow(stringResource(R.string.rail_filmchen), open) {
                // The button sits bare when off; the circle behind gives it the rail's look, filled on top when on.
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.size(RAIL_BUTTON_SIZE).background(overlayContainer(), CircleShape))
                    FilmchenButton(
                        it,
                        onClick = onOpenFilmchen,
                        // Bounds before the turn, so a turning glyph neither moves the target nor recomposes the screen.
                        modifier = Modifier.testTag(Control.FILMCHEN.name).onGloballyPositioned { c -> onFilmchenBounds(c.boundsInRoot()) }
                            .graphicsLayer { rotationZ = glyphAngle.value },
                    )
                }
            }
        }
        RailPlace(rail.timer) { seconds ->
            Crossfade(picking, animationSpec = tween(FADE_MS), label = "timer") { capsule ->
                if (capsule) {
                    TimerCapsule(seconds, glyphAngle) {
                        picking = false
                        onTimer(it)
                    }
                } else {
                    RailRow(stringResource(R.string.setting_timer), open) {
                        TimerButton(seconds, glyphAngle) { picking = true }
                    }
                }
            }
        }
        RailPlace(rail.grid?.takeIf { open }) { on ->
            RailToggle(Control.GRID, R.drawable.ic_grid, stringResource(R.string.rail_grid), RailSlot(on), open = true, glyphAngle, onClick = { onGrid(!on) })
        }
        RailPlace(rail.hasMore.takeIf { it }) {
            IconButton(onClick = { open = !open }, colors = railButtonColors()) {
                Icon(
                    painter = painterResource(R.drawable.ic_expand_more),
                    contentDescription = stringResource(if (open) R.string.rail_less else R.string.rail_more),
                    modifier = Modifier.graphicsLayer { rotationZ = arrowAngle },
                )
            }
        }
    }
}

/**
 * One place of the rail: fades like every control and opens or closes its space over the same time, so the buttons
 * below glide (#160). The gap travels with the place, a gap left behind would jump.
 */
@Composable
private fun <T : Any> RailPlace(value: T?, content: @Composable (T) -> Unit) =
    FadeAway(value, slide = Orientation.Vertical) { Box(Modifier.padding(bottom = CameraSpacing.Xs)) { content(it) } }

/** What one place of the rail shows: a switch, on or off, or the same switch grey because the mode rules it out (#160). */
private data class RailSlot(val on: Boolean, val locked: Boolean = false)

/** The reason a locked button gives, by what sets the mode apart; the button's name fills it in. */
@StringRes
private fun lockReason(mode: ScreenMode): Int = if (mode.dual) R.string.rail_locked_dual else R.string.rail_locked_night_mode

/** One switch of the rail: filled white while on; locked it is grey and [onClick] explains, [hint] shows the reason. */
@Composable
private fun RailToggle(
    control: Control,
    @DrawableRes icon: Int,
    label: String,
    slot: RailSlot,
    open: Boolean,
    glyphAngle: State<Float>,
    hint: String? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val alpha by animateFloatAsState(if (slot.locked) LOCKED_ALPHA else 1f, tween(FADE_MS), label = "locked")
    val unavailable = stringResource(R.string.rail_locked_state)
    val container by animateColorAsState(if (slot.on) scheme.onSurface else overlayContainer(), tween(FADE_MS), label = "container")
    val content by animateColorAsState(if (slot.on) scheme.surface else scheme.onSurface, tween(FADE_MS), label = "content")
    RailRow(label, open, hint) {
        IconToggleButton(
            checked = slot.on,
            onCheckedChange = { onClick() },
            // On and off blend like everything else (§7); both states get the blended colour, so nothing snaps.
            colors = IconButtonDefaults.iconToggleButtonColors(
                containerColor = container,
                contentColor = content,
                checkedContainerColor = container,
                checkedContentColor = content,
            ),
            modifier = Modifier
                .testTag(if (slot.locked) "${control.name}_LOCKED" else control.name)
                .graphicsLayer { this.alpha = alpha }
                .semantics { if (slot.locked) stateDescription = unavailable },
        ) {
            // A new symbol (flash to torch, the lens turned) cross-fades instead of swapping.
            Crossfade(icon, animationSpec = tween(FADE_MS), label = "icon") { RailIcon(it, label, glyphAngle) }
        }
    }
}

/** A button of the rail; opened, its [label] stands to the left. A [hint] takes that place, light so it stands out. */
@Composable
private fun RailRow(label: String, open: Boolean, hint: String? = null, button: @Composable () -> Unit) {
    // No spacedBy: a hidden hint has no width and must leave no gap; each pill brings its own.
    Row(verticalAlignment = Alignment.CenterVertically) {
        // The reason fades like every control and takes no height, so a second line never pushes the buttons below (§7).
        FadeAway(
            hint,
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                layout(placeable.width, 0) { placeable.place(0, -placeable.height / 2) }
            },
        ) { text ->
            Surface(
                shape = RoundedCornerShape(LOCK_HINT_RADIUS),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(end = CameraSpacing.Sm).widthIn(max = LOCK_HINT_MAX_WIDTH),
            ) {
                Text(
                    text,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        // The name glides in from the button and back, so a reason taking its place slides over instead of jumping.
        FadeAway(label.takeIf { open && hint == null }, slide = Orientation.Horizontal) { name ->
            Surface(shape = CircleShape, color = overlayContainer(), modifier = Modifier.padding(end = CameraSpacing.Sm)) {
                Text(
                    name,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs),
                )
            }
        }
        button()
    }
}

@Composable
private fun RailIcon(@DrawableRes icon: Int, label: String, glyphAngle: State<Float>) =
    Icon(painter = painterResource(icon), contentDescription = label, modifier = Modifier.graphicsLayer { rotationZ = glyphAngle.value })

@Composable
private fun railButtonColors() =
    IconButtonDefaults.iconButtonColors(containerColor = overlayContainer(), contentColor = MaterialTheme.colorScheme.onSurface)

/**
 * The timer in the rail (#136): off it is the plain timer symbol like every rail button, set it is filled white
 * with the seconds in the stopwatch. A tap opens the capsule.
 */
@Composable
private fun TimerButton(seconds: Int, glyphAngle: State<Float>, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val set = seconds > 0
    val label = stringResource(R.string.setting_timer)
    val state = if (set) stringResource(R.string.timer_seconds, seconds) else stringResource(R.string.timer_off)
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (set) scheme.onSurface else overlayContainer(),
            contentColor = if (set) scheme.surface else scheme.onSurface,
        ),
        modifier = Modifier.testTag(Control.TIMER.name).semantics { stateDescription = state },
    ) {
        if (set) TimerClock(seconds, label, digits = scheme.onSurface, glyphAngle) else RailIcon(R.drawable.ic_timer, label, glyphAngle)
    }
}

/**
 * Choice of the self-timer (#136, Google camera style): the button grows left into a capsule of stopwatches 3, 5 and
 * 10 s, and at its own place the struck-through stopwatch for off. The current value is filled white; a tap picks
 * and closes. The capsule overhangs the button by its padding, so off sits where the button was and nothing moves.
 */
@Composable
private fun TimerCapsule(seconds: Int, glyphAngle: State<Float>, onPick: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = overlayContainer(),
        modifier = Modifier.layout { measurable, constraints ->
            val overhang = CAPSULE_PADDING.roundToPx()
            val placeable = measurable.measure(constraints.copy(maxWidth = Constraints.Infinity))
            layout(placeable.width - overhang, placeable.height - 2 * overhang) { placeable.place(0, -overhang) }
        },
    ) {
        Row(Modifier.padding(CAPSULE_PADDING), horizontalArrangement = Arrangement.spacedBy(CAPSULE_PADDING)) {
            TIMER_SECONDS.drop(1).plus(0).forEach { choice ->
                val on = choice == seconds
                val label = if (choice > 0) stringResource(R.string.timer_seconds, choice) else stringResource(R.string.timer_off)
                IconButton(
                    onClick = { onPick(choice) },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (on) scheme.onSurface else CAPSULE_CHOICE,
                        contentColor = if (on) scheme.surface else scheme.onSurface,
                    ),
                    modifier = Modifier.testTag("${Control.TIMER.name}_$choice").semantics { selected = on },
                ) {
                    if (choice > 0) {
                        TimerClock(choice, label, digits = if (on) scheme.onSurface else scheme.surface, glyphAngle)
                    } else {
                        RailIcon(R.drawable.ic_timer_off_filled, label, glyphAngle)
                    }
                }
            }
        }
    }
}

/** Filled stopwatch with [seconds] inside in [digits], the colour behind it so the number reads as cut out. Always 24 dp. */
@Composable
private fun TimerClock(seconds: Int, label: String, digits: Color, glyphAngle: State<Float>) {
    // In dp, not sp: the number must stay inside the stopwatch at every font scale.
    val size = with(LocalDensity.current) { (if (seconds > 9) CLOCK_DIGITS_TWO else CLOCK_DIGITS_ONE).toSp() }
    Box(Modifier.size(CLOCK_SIZE).graphicsLayer { rotationZ = glyphAngle.value }, contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_timer_set), contentDescription = label)
        Text(
            seconds.toString(),
            color = digits,
            style = TextStyle(
                fontSize = size,
                fontWeight = FontWeight.Black,
                letterSpacing = if (seconds > 9) (-0.04).em else 0.em,
                lineHeight = size,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
            ),
            // The body's middle sits below the icon's middle (the crown takes the top).
            modifier = Modifier.offset(y = CLOCK_BODY_DROP).clearAndSetSemantics { },
        )
    }
}

/** Lines at the thirds of the viewfinder; no touch, the gestures below stay. */
@Composable
internal fun ThirdsGrid() = Canvas(Modifier.fillMaxSize()) {
    val stroke = 1.dp.toPx()
    for (i in 1..2) {
        val x = size.width * i / 3
        val y = size.height * i / 3
        drawLine(GRID_COLOR, Offset(x, 0f), Offset(x, size.height), stroke)
        drawLine(GRID_COLOR, Offset(0f, y), Offset(size.width, y), stroke)
    }
}

private val GRID_COLOR = Color.White.copy(alpha = 0.5f)

/** Container of an icon button (Material 3), the circle of every rail button. */
private val RAIL_BUTTON_SIZE = 40.dp

/** The stopwatch of the timer, as big as every rail symbol in every state (#136). */
private val CLOCK_SIZE = 24.dp

/** Seconds in the stopwatch: as bold and big as the body allows, two digits a bit smaller. */
private val CLOCK_DIGITS_ONE = 12.dp
private val CLOCK_DIGITS_TWO = 10.5.dp

/** Centre of the stopwatch body below the middle of the 24 dp icon (ic_timer_set: 13.6 of 24). */
private val CLOCK_BODY_DROP = 1.6.dp

/** Padding and gap of the timer capsule; the capsule overhangs the button by it. */
private val CAPSULE_PADDING = 4.dp

/** Circle of an unpicked choice in the capsule, a touch lighter than the capsule (#136, like Google camera). */
private val CAPSULE_CHOICE = Color.White.copy(alpha = 0.12f)

/** How long a locked button's reason stays (#160). */
private const val LOCK_HINT_MS = 3_000L

/** The reason wraps before it reaches far into the viewfinder. */
private val LOCK_HINT_MAX_WIDTH = 220.dp

/** Round ends on one line, rounded corners on two. */
private val LOCK_HINT_RADIUS = 20.dp
