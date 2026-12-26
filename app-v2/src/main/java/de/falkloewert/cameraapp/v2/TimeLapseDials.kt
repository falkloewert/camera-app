package de.falkloewert.cameraapp.v2

import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import de.falkloewert.cameraapp.core.camera.TimeLapse
import de.falkloewert.cameraapp.core.ui.components.FADE_MS
import de.falkloewert.cameraapp.core.ui.components.SLIDE_EASING
import de.falkloewert.cameraapp.core.ui.components.StepWheelPill
import de.falkloewert.cameraapp.core.ui.components.WheelCell
import de.falkloewert.cameraapp.core.ui.theme.CameraChromeColors
import de.falkloewert.cameraapp.core.ui.theme.CameraSpacing
import de.falkloewert.cameraapp.core.ui.theme.CameraTextStyles
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToLong

/** What ends a time lapse by itself (#219): so long filmed, or a video so long. The other one follows from the speed. */
@Immutable
sealed interface TimeLapseLimit {
    val ms: Long
    fun recordingMs(factor: Int): Long
    fun clipMs(factor: Int): Long

    data class Recording(override val ms: Long) : TimeLapseLimit {
        override fun recordingMs(factor: Int) = ms
        override fun clipMs(factor: Int) = TimeLapse.clipDurationMs(ms, factor)
    }

    data class Clip(override val ms: Long) : TimeLapseLimit {
        override fun recordingMs(factor: Int) = ms * factor
        override fun clipMs(factor: Int) = ms
    }
}

private const val SECOND = 1_000L
private const val MINUTE = 60 * SECOND
private const val HOUR = 60 * MINUTE

/**
 * The three tiles of the time-lapse sheet (#217, #219), one sum: recording = speed × video. [steps] are all the wheel
 * has, [stops] the ones in the pill, up to the last one, so nothing hides behind a gesture. The speed counts in times, the others in milliseconds; null is „no limit“.
 */
internal enum class LapseDial(
    val tile: Control, val setting: Control, @param:StringRes val label: Int, val steps: List<Long?>, val stops: List<Long?>,
) {
    SPEED(Control.PRO_SPEED, Control.SPEED_SETTING, R.string.pro_speed, TimeLapse.FACTORS.map(Int::toLong), listOf(5L, 10L, 30L, 120L, 1800L)),

    // Up to 8 h: leaving the app ends the recording, a night is what a phone on a charger holds out.
    RECORDING(
        Control.PRO_RECORD_TIME, Control.LENGTH_SETTING, R.string.pro_record_time,
        listOf(null, MINUTE, 5 * MINUTE, 10 * MINUTE, 30 * MINUTE, HOUR, 2 * HOUR, 4 * HOUR, 8 * HOUR),
        listOf(null, 5 * MINUTE, 10 * MINUTE, 30 * MINUTE, HOUR, 8 * HOUR),
    ),
    CLIP(
        Control.PRO_CLIP_LENGTH, Control.LENGTH_SETTING, R.string.pro_clip_length,
        listOf(null, 5 * SECOND, 10 * SECOND, 15 * SECOND, 20 * SECOND, 30 * SECOND, 45 * SECOND, MINUTE, 2 * MINUTE),
        listOf(null, 10 * SECOND, 20 * SECOND, 30 * SECOND, MINUTE, 2 * MINUTE),
    ),
    ;

    companion object {
        fun of(tile: Control?): LapseDial? = entries.firstOrNull { it.tile == tile }
    }
}

/** What the time-lapse sheet sets, before the recording. */
@Immutable
internal data class LapseSetting(val factor: Int, val limit: TimeLapseLimit?) {

    fun value(dial: LapseDial): Long? = when (dial) {
        LapseDial.SPEED -> factor.toLong()
        LapseDial.RECORDING -> limit?.recordingMs(factor)
        LapseDial.CLIP -> limit?.clipMs(factor)
    }

    /** Only the result of the other two: it has no circle in the pill, so it is clear which one counts. */
    fun calculated(dial: LapseDial): Boolean = when (dial) {
        LapseDial.SPEED -> false
        LapseDial.RECORDING -> limit is TimeLapseLimit.Clip
        LapseDial.CLIP -> limit is TimeLapseLimit.Recording
    }

    /** Where the wheel stands; a calculated value between two steps starts at the nearest. */
    fun step(dial: LapseDial): Int = nearest(dial.steps, value(dial))

    /** The pill's stop that is chosen, -1 for a calculated value. */
    fun stop(dial: LapseDial): Int = if (calculated(dial)) -1 else nearest(dial.stops, value(dial))

    /** The stops as they read: like the zoom, a value from the wheel stands in the nearest place. */
    fun shown(dial: LapseDial): List<Long?> =
        dial.stops.mapIndexed { index, stop -> if (index == stop(dial)) value(dial) else stop }
}

/** Nearest by ratio, so 1 h is as far from 30 min as from 2 h; null only fits null. */
private fun nearest(values: List<Long?>, value: Long?): Int {
    if (value == null) return values.indexOf(null)
    return values.indices.filter { values[it] != null }
        .minBy { abs(ln(value.coerceAtLeast(1) / values[it]!!.toDouble())) }
}

/** Null while the speed cannot be chosen: other modes, recording, counting down. */
internal val CameraScreenState.lapse: LapseSetting?
    get() = timeLapseFactor?.takeIf { timeLapseFactors.isNotEmpty() }?.let { LapseSetting(it, timeLapseLimit) }

internal const val NO_LIMIT = "∞"

/** Short for tiles, pills and wheels: `10s`, `2.5s`, `1m40`, `5m`, `1h30`. */
internal fun shortDuration(ms: Long?): String {
    if (ms == null) return NO_LIMIT
    val (big, small) = split(ms) ?: return if (ms < SECOND) "<1s" else "${seconds(ms)}s"
    return "${big.first}${big.second[0]}" + if (small.first > 0) small.first.toString().padStart(2, '0') else ""
}

/** Written out for sentences and TalkBack: `2.5 s`, `1 min 40 s`, `1 h 30 min`. */
internal fun longDuration(ms: Long): String {
    val (big, small) = split(ms) ?: return if (ms < SECOND) "under 1 s" else "${seconds(ms)} s"
    return "${big.first} ${big.second}" + if (small.first > 0) " ${small.first} ${small.second}" else ""
}

/** The two units a duration from one minute on needs, null below. */
private fun split(ms: Long): Pair<Pair<Long, String>, Pair<Long, String>>? {
    val seconds = (ms / SECOND.toDouble()).roundToLong()
    val minutes = (ms / MINUTE.toDouble()).roundToLong()
    return when {
        seconds < 60 -> null
        seconds < 3600 -> (seconds / 60 to "min") to (seconds % 60 to "s")
        else -> (minutes / 60 to "h") to (minutes % 60 to "min")
    }
}

/** One decimal below ten seconds, where it still says something. */
private fun seconds(ms: Long): String =
    BigDecimal(ms).divide(BigDecimal(SECOND), if (ms < 10 * SECOND) 1 else 0, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

internal fun LapseDial.short(value: Long?): String =
    if (this == LapseDial.SPEED) speedChipLabel(ScreenMode.TIME_LAPSE, checkNotNull(value).toInt()) else shortDuration(value)

@Composable
internal fun LapseDial.long(value: Long?): String = when {
    this == LapseDial.SPEED -> stringResource(R.string.time_lapse_factor, checkNotNull(value).toInt())
    value == null -> stringResource(R.string.time_lapse_no_limit)
    else -> longDuration(value)
}

/** The value in a tile; „=“ marks the calculated one. */
internal fun LapseSetting.tileText(dial: LapseDial): String =
    (if (calculated(dial)) "= " else "") + dial.short(value(dial))

/** For the rate without a limit: long enough that the video is worth naming. */
internal fun rateExampleMs(factor: Int): Long = if (factor <= 60) MINUTE else HOUR

/** What the three values mean, in one sentence above the pill. */
@Composable
internal fun LapseSummary(setting: LapseSetting) {
    val factor = setting.factor
    val limit = setting.limit
    val text = if (limit == null) {
        val example = rateExampleMs(factor)
        stringResource(R.string.time_lapse_rate, longDuration(example), longDuration(TimeLapse.clipDurationMs(example, factor)))
    } else {
        stringResource(R.string.time_lapse_stops, longDuration(limit.recordingMs(factor)), longDuration(limit.clipMs(factor)))
    }
    Text(
        text = text,
        modifier = Modifier
            .padding(horizontal = CameraSpacing.Md, vertical = CameraSpacing.Xs)
            .testTag("LAPSE_SUMMARY")
            .animateContentSize(tween(FADE_MS, easing = SLIDE_EASING), Alignment.Center),
        style = CameraTextStyles.zoomStop,
        color = CameraChromeColors.primaryGlyph,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * Pill and wheel of one [dial]. The speed starts with a grey „Auto“ (#220): planned, a tap says so through [onHint].
 */
@Composable
internal fun LapsePill(
    dial: LapseDial,
    setting: LapseSetting,
    glyphAngle: State<Float>,
    onSet: (Long?) -> Unit,
    onTurning: (Boolean) -> Unit,
    onHint: (String) -> Unit,
) {
    val soon = stringResource(R.string.pro_soon)
    val auto = WheelCell(
        label = stringResource(R.string.time_lapse_auto),
        description = stringResource(R.string.time_lapse_auto_description),
        locked = soon,
        tag = "${dial.setting.name}_AUTO",
    ).takeIf { dial == LapseDial.SPEED }
    val cells = listOfNotNull(auto) + setting.shown(dial).map { value ->
        WheelCell(
            label = dial.short(value),
            description = dial.long(value),
            tag = "${dial.setting.name}_${if (dial == LapseDial.SPEED) value else value?.div(SECOND) ?: "OFF"}",
        )
    }
    val before = cells.size - dial.stops.size
    val stop = setting.stop(dial)
    StepWheelPill(
        description = stringResource(dial.label),
        steps = dial.steps.map(dial::short),
        step = setting.step(dial),
        onStep = { onSet(dial.steps[it]) },
        cells = cells,
        selected = if (stop < 0) -1 else stop + before,
        onCell = { if (it < before) onHint(soon) else onSet(dial.stops[it - before]) },
        onTurning = onTurning,
        glyphAngle = glyphAngle,
    )
}
