package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.FadeAway
import de.falkloewert.cameraapp.core.ui.components.LOCKED_ALPHA
import de.falkloewert.cameraapp.core.ui.components.Locked
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
import de.falkloewert.cameraapp.core.ui.components.TAP_MS
import de.falkloewert.cameraapp.core.ui.components.fadeAlpha
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.filmchen.FilmchenButton
import de.falkloewert.cameraapp.feature.filmchen.FilmchenState
import de.falkloewert.cameraapp.feature.filmchen.targetSummary
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// Manual expansion is quicker than the mode/recording visibility changes in Presence.
private fun foldDuration(open: Boolean?) = when (open) {
    true -> 150
    false -> 120
    null -> FADE_MS // No arrow during a recording or countdown.
}

/**
 * The rail top right (#125, like Snapchat): light, night, dual and Filmchen as symbols, the timer too while set
 * (#136), otherwise it and the grid sit behind the arrow; opened, every button carries its name. While recording the
 * lens switch (#195) sits above the light, in a paused recording the pause timer (#197) under it. [capsule]: the button
 * whose capsule is open (timer, pause timer, Filmchen), one at a time; the screen closes it on a viewfinder tap. [filmchen] null hides the Filmchen button (recording, not loaded).
 */
@Composable
internal fun Rail(
    rail: RailState,
    filmchen: FilmchenState?,
    glyphAngle: State<Float>,
    onLight: () -> Unit,
    onNight: () -> Unit,
    onDual: () -> Unit,
    onFilmchen: (FilmchenPick) -> Unit,
    onFilmchenBounds: (Rect) -> Unit,
    onTimer: (Int) -> Unit,
    capsule: Control?,
    onCapsule: (Control?) -> Unit,
    onGrid: (Boolean) -> Unit,
    onPauseTimer: (Int) -> Unit,
    onSwitchLens: () -> Unit,
    modifier: Modifier = Modifier,
    switchTurn: State<Float>? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val fold = open.takeIf { rail.hasMore }
    LaunchedEffect(rail.hasMore) { if (!rail.hasMore) open = false }
    // The capsule (#136) closes whenever one of its buttons comes or goes: recording, resuming, a countdown, another mode.
    LaunchedEffect(rail.timer == null, rail.pauseTimer == null, filmchen == null) { onCapsule(null) }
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
            control, icon, label, slot, fold, glyphAngle,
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
    val arrowAngle = animateFloatAsState(if (open) 180f else 0f, tween(foldDuration(fold), easing = SLIDE_EASING), label = "arrow")
    RailColumn(modifier) {
        // Every button fades in and away (Presence.kt), also when a recording or countdown starts. One place per
        // button: a button turning grey only dims, nothing below moves; one that goes closes its gap gliding (§7).
        RailPlace(rail.lensSwitch) { enabled ->
            RailRow(stringResource(R.string.switch_camera), fold) {
                // Grey as a whole while a photo or a stop holds it (like a locked button), the disc stays.
                val alpha = animateFloatAsState(if (enabled) 1f else LOCKED_ALPHA, tween(FADE_MS), label = "lensSwitch")
                IconButton(
                    onClick = onSwitchLens,
                    enabled = enabled,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = overlayContainer(),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        disabledContainerColor = overlayContainer(),
                        disabledContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    modifier = Modifier.testTag(Control.RECORDING_LENS_SWITCH.name).graphicsLayer { this.alpha = alpha.value },
                ) {
                    SwitchArrows(32.dp, glyphAngle, switchTurn)
                }
            }
        }
        val lightKind = rail.light ?: lock?.light
        RailPlace(lightKind?.let { kind -> slot(Control.LIGHT, rail.lightOn.takeIf { rail.light != null })?.let { kind to it } }) { (kind, s) ->
            val (icon, label) = when (kind) {
                LightKind.FLASH -> R.drawable.ic_flash to R.string.rail_flash
                LightKind.TORCH -> R.drawable.ic_torch to R.string.rail_torch
                LightKind.RING -> R.drawable.ic_torch to R.string.rail_ring_light
            }
            toggle(Control.LIGHT, icon, stringResource(label), s, onLight)
        }
        RailPlace(rail.pauseTimer) { seconds ->
            TimerCapsule(Control.PAUSE_TIMER, stringResource(R.string.rail_pause_timer), seconds, capsule == Control.PAUSE_TIMER, glyphAngle, onOpen = { onCapsule(Control.PAUSE_TIMER) }) {
                onCapsule(null)
                onPauseTimer(it)
            }
        }
        // Moon with an A: auto night; whether night runs right now shows the moon in the shutter (#142).
        RailPlace(slot(Control.NIGHT, rail.night)) { s -> toggle(Control.NIGHT, R.drawable.ic_night_auto, stringResource(R.string.night_auto), s, onNight) }
        RailPlace(slot(Control.DUAL, rail.dual)) { s -> toggle(Control.DUAL, R.drawable.ic_dual, stringResource(R.string.mode_dual), s, onDual) }
        RailPlace(filmchen) { FilmchenCapsule(it, capsule == Control.FILMCHEN, fold, glyphAngle, onCapsule, onFilmchen, onFilmchenBounds) }
        // Off, the timer waits behind the arrow; set, it stays in sight with its seconds (Falk 2026-12-16).
        RailFold(
            timer = rail.timer?.takeIf { open || it > 0 || capsule == Control.TIMER },
            grid = rail.grid?.takeIf { open },
            fold = fold,
            timerContent = { seconds ->
                val picking = capsule == Control.TIMER
                val label = stringResource(R.string.setting_timer)
                Box(contentAlignment = Alignment.CenterEnd) {
                    RailLabel(
                        label.takeIf { fold == true && !picking },
                        foldDuration(fold),
                        Modifier.padding(end = RAIL_BUTTON_SIZE + CAPSULE_GAP * 2),
                    )
                    TimerCapsule(Control.TIMER, label, seconds, picking, glyphAngle, onOpen = { onCapsule(Control.TIMER) }) {
                        onCapsule(null)
                        onTimer(it)
                    }
                }
            },
            gridContent = { on ->
                RailToggle(Control.GRID, R.drawable.ic_grid, stringResource(R.string.rail_grid), RailSlot(on), open = true, glyphAngle, onClick = { onGrid(!on) })
            },
            arrowContent = {
                IconButton(onClick = { open = !open }, colors = railButtonColors()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_expand_more),
                        contentDescription = stringResource(if (open) R.string.rail_less else R.string.rail_more),
                        modifier = Modifier.graphicsLayer { rotationZ = arrowAngle.value },
                    )
                }
            },
        )
    }
}

/**
 * The rail's column. It scrolls only when its buttons do not fit: a scroll container clips, and the names and lock
 * reasons, which reach left past the narrower rows while they fade, would lose their left end (Falk 2026-12-19).
 */
@Composable
private fun RailColumn(modifier: Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier) {
        var contentHeight by remember { mutableIntStateOf(0) }
        val scrolls = contentHeight > constraints.maxHeight
        Box(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) {
            Column(Modifier.onSizeChanged { contentHeight = it.height }, horizontalAlignment = Alignment.End) { content() }
        }
    }
}

/**
 * The places behind the arrow (timer, grid) and the arrow itself. Opening and closing, they fade where they stand
 * and only the arrow glides over them to its new place (Falk 2026-12-19); nothing above or below moves. A set timer
 * stays in sight and the arrow sits under it.
 */
@Composable
private fun RailFold(
    timer: Int?,
    grid: Boolean?,
    fold: Boolean?,
    timerContent: @Composable (Int) -> Unit,
    gridContent: @Composable (Boolean) -> Unit,
    arrowContent: @Composable () -> Unit,
) {
    val places = listOf(
        foldPlace(timer, foldDuration(fold)) { timerContent(it) },
        foldPlace(grid, foldDuration(fold)) { gridContent(it) },
        foldPlace(fold, FADE_MS) { arrowContent() },
    )
    Layout(contents = places.map { it.content }) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.firstOrNull()?.measure(loose) }
        val width = placeables.maxOf { it?.width ?: 0 }
        // Every place keeps its own spot; the arrow, last, goes below what is (still) shown.
        var top = 0
        var shown = 0f
        val tops = placeables.mapIndexed { i, p ->
            val h = p?.height ?: 0
            val y = if (i == placeables.lastIndex) shown.roundToInt() else top
            top += h
            shown += h * places[i].presence.value
            y
        }
        layout(width, shown.roundToInt()) {
            placeables.forEachIndexed { i, p -> p?.place(width - p.width, tops[i]) }
        }
    }
}

private class FoldPlace(val presence: State<Float>, val content: @Composable () -> Unit)

/** A place of [RailFold]: fades in and out with [value], the last value stays while it fades; gone, it is not composed. */
@Composable
private fun <T : Any> foldPlace(value: T?, durationMs: Int, content: @Composable (T) -> Unit): FoldPlace {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    val presence = animateFloatAsState(if (value != null) 1f else 0f, tween(durationMs, easing = SLIDE_EASING), label = "fold")
    val composed by remember { derivedStateOf { presence.value > 0f } }
    return FoldPlace(presence) {
        val shown = last
        if (shown != null && (value != null || composed)) {
            Box(Modifier.padding(bottom = CameraSpacing.Xs).fadeAlpha { presence.value }) {
                Locked(value == null) { content(shown) }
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
internal fun lockReason(mode: ScreenMode): Int = when {
    mode == ScreenMode.SCAN -> R.string.rail_locked_scan
    mode.guided -> R.string.rail_locked_guided
    mode.dual -> R.string.rail_locked_dual
    mode.astro -> R.string.rail_locked_astro_mode
    else -> R.string.rail_locked_night_mode
}

/** One switch of the rail: filled white while on; locked it is grey and [onClick] explains, [hint] shows the reason. */
@Composable
private fun RailToggle(
    control: Control,
    @DrawableRes icon: Int,
    label: String,
    slot: RailSlot,
    open: Boolean?,
    glyphAngle: State<Float>,
    hint: String? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val alpha = animateFloatAsState(if (slot.locked) LOCKED_ALPHA else 1f, tween(FADE_MS), label = "locked")
    val unavailable = stringResource(R.string.rail_locked_state)
    val container by animateColorAsState(if (slot.on) scheme.primary else overlayContainer(), tween(TAP_MS), label = "container")
    val content by animateColorAsState(if (slot.on) scheme.onPrimary else scheme.onSurface, tween(TAP_MS), label = "content")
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
                .graphicsLayer { this.alpha = alpha.value }
                .semantics { if (slot.locked) stateDescription = unavailable },
        ) {
            // A new symbol (flash to torch, the lens turned) cross-fades instead of swapping.
            Crossfade(icon, animationSpec = tween(FADE_MS), label = "icon") { RailIcon(it, label, glyphAngle) }
        }
    }
}

/** A button of the rail; opened, its [label] stands to the left. A [hint] takes that place, light so it stands out. */
@Composable
private fun RailRow(label: String, open: Boolean?, hint: String? = null, button: @Composable () -> Unit) {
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
        RailLabel(label.takeIf { open == true && hint == null }, foldDuration(open))
        button()
    }
}

/** [live]: TalkBack reads the pill when it comes or changes. */
@Composable
private fun RailLabel(label: String?, durationMs: Int, modifier: Modifier = Modifier, maxWidth: Dp = Dp.Unspecified, live: Boolean = false) {
    FadeAway(label, modifier, slide = Orientation.Horizontal, durationMs = durationMs) { name ->
        Surface(shape = CircleShape, color = overlayContainer(), modifier = Modifier.padding(end = CameraSpacing.Sm).widthIn(max = maxWidth)) {
            Text(
                name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs)
                    .semantics { if (live) liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun RailIcon(@DrawableRes icon: Int, label: String, glyphAngle: State<Float>) =
    Icon(painter = painterResource(icon), contentDescription = label, modifier = Modifier.graphicsLayer { rotationZ = glyphAngle.value })

@Composable
private fun railButtonColors() =
    IconButtonDefaults.iconButtonColors(containerColor = overlayContainer(), contentColor = MaterialTheme.colorScheme.onSurface)

/**
 * The shell of a rail button that grows left, at the same height, into [places] round places (#136): [others] to the
 * left while [open] or still shrinking, [home] at the button's own place, open or closed. Only the width moves, so
 * nothing below shifts.
 */
@Composable
private fun Capsule(open: Boolean, places: Int, others: @Composable () -> Unit, home: @Composable (open: Boolean) -> Unit) {
    val width by animateDpAsState(
        if (open) RAIL_BUTTON_SIZE * places + CAPSULE_GAP * (places - 1) else RAIL_BUTTON_SIZE,
        tween(CAPSULE_MS),
        label = "capsule",
    )
    // The padding gives the 48 dp place of every rail button, so the capsule's right end sits on the rail's axis.
    Box(
        Modifier.padding(CAPSULE_GAP).size(width, RAIL_BUTTON_SIZE).clip(CircleShape).background(overlayContainer()),
        contentAlignment = Alignment.CenterEnd,
    ) {
        // Laid out at full width from the right and clipped by the growing capsule; closed, the choices are left out.
        Row(
            Modifier.wrapContentWidth(Alignment.End, unbounded = true).then(if (open) Modifier.selectableGroup() else Modifier),
            horizontalArrangement = Arrangement.spacedBy(CAPSULE_GAP),
        ) {
            if (open || width > RAIL_BUTTON_SIZE) others()
            // The button turns into the choice at its own place and back while the capsule grows and shrinks.
            Crossfade(open, animationSpec = tween(CAPSULE_MS), label = "capsuleHome") { shown -> Locked(shown != open) { home(shown) } }
        }
    }
}

/**
 * One round place of a [Capsule], filled white while [on]. A plain 40 dp circle, not IconButton: its 48 dp touch frame
 * would push the places apart and off centre. Compose widens the touch target itself, up to the middle of the gap to
 * the neighbour.
 */
@Composable
private fun CapsulePlace(on: Boolean, tag: String, action: Modifier, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (on) scheme.primary else scheme.primary.copy(alpha = 0f), tween(CAPSULE_MS), label = "placeFill")
    val glyph by animateColorAsState(if (on) scheme.onPrimary else scheme.onSurface, tween(CAPSULE_MS), label = "placeGlyph")
    Box(
        Modifier.size(RAIL_BUTTON_SIZE).clip(CircleShape).background(fill)
            .then(action).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { CompositionLocalProvider(LocalContentColor provides glyph, content = content) }
}

/** What a tap in the Filmchen capsule wants (#356): on with the last one, a new one, off, or the card with all of them. */
internal enum class FilmchenPick { ON, NEW, OFF, MORE }

/**
 * Filmchen in the rail (#356): one tap switches it on with the last one and opens the capsule, so a second tap on the
 * same spot switches it off again; while on, a tap only opens it. From the left: the card with all of them, a new one,
 * on (only with one to go back to) and, at the button's own place, off. The pill beside it names the target. It closes
 * by itself after [FILMCHEN_CAPSULE_MS], since the tap has already done what was wanted.
 */
@Composable
private fun FilmchenCapsule(
    state: FilmchenState,
    picking: Boolean,
    fold: Boolean?,
    glyphAngle: State<Float>,
    onCapsule: (Control?) -> Unit,
    onPick: (FilmchenPick) -> Unit,
    onBounds: (Rect) -> Unit,
) {
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(picking) {
        if (picking) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(FILMCHEN_CAPSULE_MS, containsIcons = true, containsText = true, containsControls = true) ?: FILMCHEN_CAPSULE_MS)
            onCapsule(null)
        }
    }
    val on = state.target.enabled
    // turnOn() saves target.json on IO before publishing state: show the expected target right away so "off" does not flash white.
    var turningOn by remember { mutableStateOf(false) }
    LaunchedEffect(on, picking) { if (on || !picking) turningOn = false }
    val turning = turningOn && picking && !on
    val shownOn = on || turning
    val shownActive = state.active ?: state.last.takeIf { turning }
    val current = state.active ?: state.last
    // Keep the open place count while the capsule shrinks (e.g. picking "neu"), so the buttons do not jump mid-close.
    var hadOnPlace by remember { mutableStateOf(current != null) }
    if (picking) hadOnPlace = current != null
    val showOnPlace = if (picking) current != null else hadOnPlace
    val pick = { choice: FilmchenPick ->
        onCapsule(null)
        onPick(choice)
    }
    @Composable
    fun Place(choice: FilmchenPick, selected: Boolean, @DrawableRes icon: Int, label: String) = CapsulePlace(
        selected,
        "${Control.FILMCHEN.name}_${choice.name}",
        // The card is no state, so it is a button beside the group's choices.
        if (choice == FilmchenPick.MORE) {
            Modifier.clickable(role = Role.Button) { pick(choice) }
        } else {
            Modifier.selectable(selected = selected, role = Role.RadioButton) { pick(choice) }
        },
    ) { RailIcon(icon, label, glyphAngle) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Measured after the capsule, so a long name gives way, never a button.
        RailLabel(
            if (picking) targetSummary(state, turningOn = turning) else stringResource(R.string.rail_filmchen).takeIf { fold == true },
            if (picking) CAPSULE_MS else foldDuration(fold),
            Modifier.weight(1f, fill = false),
            maxWidth = TARGET_MAX_WIDTH,
            live = picking,
        )
        Box(contentAlignment = Alignment.CenterEnd) {
            Capsule(
                open = picking,
                places = if (showOnPlace) 4 else 3,
                others = {
                    Place(FilmchenPick.MORE, false, R.drawable.ic_more, stringResource(R.string.filmchen_pick_more))
                    Place(FilmchenPick.NEW, shownOn && shownActive == null, R.drawable.ic_add, stringResource(R.string.filmchen_new))
                    if (showOnPlace) Place(FilmchenPick.ON, shownOn && shownActive != null, R.drawable.ic_filmchen, stringResource(R.string.filmchen_pick_on))
                },
                home = { open ->
                    if (open) {
                        Place(FilmchenPick.OFF, !shownOn, R.drawable.ic_filmchen_off, stringResource(R.string.filmchen_pick_off))
                    } else {
                        Box(Modifier.size(RAIL_BUTTON_SIZE))
                    }
                },
            )
            // Over the capsule, not in it: its round clip would cut off the badge. The place stays the flight's target
            // (CaptureFlight) while the capsule is open; bounds before the turn, so a turning glyph does not move it.
            Box(Modifier.size(RAIL_BUTTON_SIZE + CAPSULE_GAP * 2).onGloballyPositioned { c -> onBounds(c.boundsInRoot()) }) {
                val button = animateFloatAsState(if (picking) 0f else 1f, tween(CAPSULE_MS), label = "filmchenButton")
                val composed by remember { derivedStateOf { button.value > 0f } }
                if (!picking || composed) {
                    FilmchenButton(
                        state,
                        onClick = {
                            // Still fading, it already is the "off" below it: a quick second tap must count (#356).
                            if (picking) {
                                pick(FilmchenPick.OFF)
                            } else {
                                if (!on) {
                                    turningOn = true
                                    onPick(FilmchenPick.ON)
                                }
                                onCapsule(Control.FILMCHEN)
                            }
                        },
                        modifier = Modifier
                            .then(if (picking) Modifier.clearAndSetSemantics {} else Modifier.testTag(Control.FILMCHEN.name))
                            .fadeAlpha { button.value }
                            .graphicsLayer { rotationZ = glyphAngle.value },
                    )
                }
            }
        }
    }
}

/**
 * The timer in the rail (#136, Google camera style). Closed it is one rail button: off the plain timer symbol, set
 * filled white with the seconds in the stopwatch. A tap grows it into a [Capsule] of
 * stopwatches 3, 5 and 10 s and, at the button's own place, the struck-through stopwatch for off; the current value
 * is filled white, a tap picks and closes. The pause timer
 * (#197) is the same capsule; [control] gives the test tags, [label] the name.
 */
@Composable
private fun TimerCapsule(
    control: Control,
    label: String,
    seconds: Int,
    picking: Boolean,
    glyphAngle: State<Float>,
    onOpen: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val choices = TIMER_SECONDS.drop(1)
    // One of the group: TalkBack says which one is selected, like the zoom stops.
    fun pick(choice: Int) = Modifier.selectable(selected = choice == seconds, role = Role.RadioButton) { onPick(choice) }
    Capsule(
        open = picking,
        places = choices.size + 1,
        others = {
            choices.forEach { choice ->
                val choiceLabel = stringResource(R.string.timer_seconds, choice)
                val on = picking && choice == seconds
                val digits by animateColorAsState(if (on) scheme.primary else scheme.surface, tween(CAPSULE_MS), label = "digits")
                CapsulePlace(on, "${control.name}_$choice", pick(choice)) {
                    TimerClock(choice, choiceLabel, digits, glyphAngle)
                }
            }
        },
        home = { open ->
            if (open) {
                CapsulePlace(seconds == 0, "${control.name}_0", pick(0)) {
                    TimerIcon(R.drawable.ic_timer_off_filled, stringResource(R.string.timer_off), glyphAngle)
                }
            } else {
                val state = if (seconds > 0) stringResource(R.string.timer_seconds, seconds) else stringResource(R.string.timer_off)
                Box(Modifier.semantics { stateDescription = state }) {
                    CapsulePlace(seconds > 0, control.name, Modifier.clickable(role = Role.Button, onClick = onOpen)) {
                        if (seconds > 0) TimerClock(seconds, label, digits = scheme.primary, glyphAngle) else TimerIcon(R.drawable.ic_timer, label, glyphAngle)
                    }
                }
            }
        },
    )
}

/** A timer symbol at the stopwatch's size, so off, set and the choices are all equally big. */
@Composable
private fun TimerIcon(@DrawableRes icon: Int, label: String, glyphAngle: State<Float>) =
    Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(CLOCK_SIZE).graphicsLayer { rotationZ = glyphAngle.value })

/** Filled stopwatch with [seconds] inside in [digits], the colour behind it so the number reads as cut out. Always [CLOCK_SIZE]. */
@Composable
private fun TimerClock(seconds: Int, label: String, digits: Color, glyphAngle: State<Float>) {
    // In dp, not sp: the number must stay inside the stopwatch at every font scale.
    val size = with(LocalDensity.current) { (if (seconds > 9) CLOCK_DIGITS_TWO else CLOCK_DIGITS_ONE).toSp() }
    Box(Modifier.size(CLOCK_SIZE).graphicsLayer { rotationZ = glyphAngle.value }, contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_timer_set), contentDescription = label, modifier = Modifier.size(CLOCK_SIZE))
        Text(
            seconds.toString(),
            color = digits,
            style = TextStyle(
                fontSize = size,
                fontWeight = FontWeight.Black,
                letterSpacing = if (seconds > 9) (-0.06).em else 0.em,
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

/** The timer's symbol in every state, closed and in the capsule (#136, Falk: all equally big). */
private val CLOCK_SIZE = 28.dp

/** Seconds in the stopwatch: as bold and big as the body allows, two digits only a touch smaller. */
private val CLOCK_DIGITS_ONE = 12.8.dp
private val CLOCK_DIGITS_TWO = 12.2.dp

/** Centre of the stopwatch body below the middle of the icon (ic_timer_set: 13.6 of 24). */
private val CLOCK_BODY_DROP = 1.9.dp

/** Gap between the places of a capsule. */
private val CAPSULE_GAP = 4.dp

/** The capsule grows and shrinks faster than the fades (§7), it is a direct answer to the tap (Falk: quick). */
private const val CAPSULE_MS = 150

/** How long the Filmchen capsule stays without a tap (#356). */
private const val FILMCHEN_CAPSULE_MS = 4_000L

/** The target's name beside the Filmchen capsule; with it the two still fit a 360 dp wide screen. */
private val TARGET_MAX_WIDTH = 150.dp

/** How long a locked button's reason stays (#160). */
private const val LOCK_HINT_MS = 3_000L

/** The reason wraps before it reaches far into the viewfinder. */
private val LOCK_HINT_MAX_WIDTH = 220.dp

/** Round ends on one line, rounded corners on two. */
private val LOCK_HINT_RADIUS = 20.dp
