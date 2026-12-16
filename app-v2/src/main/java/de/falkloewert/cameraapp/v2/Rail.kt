package de.falkloewert.cameraapp.v2

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.feature.filmchen.FilmchenButton
import de.falkloewert.cameraapp.feature.filmchen.FilmchenState

/**
 * The rail top right (#125, like Snapchat): light, night, dual and Filmchen as symbols, timer and grid behind the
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
    onTimer: () -> Unit,
    onGrid: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(rail.hasMore) { if (!rail.hasMore) open = false }
    Column(
        modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(CameraSpacing.Xs),
    ) {
        // Every button fades in and away (Presence.kt), also when a recording or countdown starts.
        FadeAway(rail.light) { kind ->
            val (icon, label) = when (kind) {
                LightKind.FLASH -> R.drawable.ic_flash to R.string.rail_flash
                LightKind.TORCH -> R.drawable.ic_torch to R.string.rail_torch
                LightKind.RING -> R.drawable.ic_torch to R.string.rail_ring_light
            }
            RailToggle(Control.LIGHT, icon, stringResource(label), rail.lightOn, open, glyphAngle, onLight)
        }
        // Moon with an A: auto night; whether night runs right now shows the moon in the shutter (#142).
        FadeAway(rail.night) { on ->
            RailToggle(Control.NIGHT, R.drawable.ic_night_auto, stringResource(R.string.night_auto), on, open, glyphAngle, onNight)
        }
        FadeAway(rail.dual) { on -> RailToggle(Control.DUAL, R.drawable.ic_dual, stringResource(R.string.mode_dual), on, open, glyphAngle, { onDual() }) }
        FadeAway(filmchen) {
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
        FadeAway(rail.timer?.takeIf { open }) { seconds ->
            RailRow(stringResource(R.string.setting_timer), open = true) {
                TimerBadge(seconds) {
                    IconButton(onClick = onTimer, colors = railButtonColors(), modifier = Modifier.testTag(Control.TIMER.name)) {
                        RailIcon(R.drawable.ic_timer, stringResource(R.string.setting_timer), glyphAngle)
                    }
                }
            }
        }
        FadeAway(rail.grid?.takeIf { open }) { on ->
            RailToggle(Control.GRID, R.drawable.ic_grid, stringResource(R.string.rail_grid), on, open = true, glyphAngle, { onGrid(!on) })
        }
        FadeAway(rail.hasMore.takeIf { it }) {
            // A set self-timer stays visible on the closed arrow, so a delayed shutter does not come as a surprise.
            TimerBadge(rail.timer.takeIf { !open } ?: 0) {
                IconButton(onClick = { open = !open }, colors = railButtonColors()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_expand_more),
                        contentDescription = stringResource(if (open) R.string.rail_less else R.string.rail_more),
                        modifier = Modifier.graphicsLayer { rotationZ = if (open) 180f else 0f },
                    )
                }
            }
        }
    }
}

/** One switch of the rail: filled white while on. */
@Composable
private fun RailToggle(
    control: Control,
    @DrawableRes icon: Int,
    label: String,
    on: Boolean,
    open: Boolean,
    glyphAngle: State<Float>,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    RailRow(label, open) {
        IconToggleButton(
            checked = on,
            onCheckedChange = { onClick() },
            colors = IconButtonDefaults.iconToggleButtonColors(
                containerColor = overlayContainer(),
                contentColor = scheme.onSurface,
                checkedContainerColor = scheme.onSurface,
                checkedContentColor = scheme.surface,
            ),
            modifier = Modifier.testTag(control.name),
        ) { RailIcon(icon, label, glyphAngle) }
    }
}

/** A button of the rail; opened, its [label] stands to the left. */
@Composable
private fun RailRow(label: String, open: Boolean, button: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CameraSpacing.Sm)) {
        if (open) {
            Surface(shape = CircleShape, color = overlayContainer()) {
                Text(
                    label,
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

/** [seconds] of the self-timer as badge; 0 shows none. The badge sits outside: inside, the round clip cuts it off. */
@Composable
private fun TimerBadge(seconds: Int, content: @Composable () -> Unit) =
    BadgedBox(badge = { if (seconds > 0) Badge { Text(stringResource(R.string.timer_seconds, seconds)) } }) { content() }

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
