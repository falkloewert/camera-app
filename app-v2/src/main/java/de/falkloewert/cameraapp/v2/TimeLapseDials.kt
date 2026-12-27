package de.falkloewert.cameraapp.v2

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import de.falkloewert.cameraapp.core.camera.TimeLapse
import de.falkloewert.cameraapp.core.ui.components.StepWheelPill
import de.falkloewert.cameraapp.core.ui.components.WheelCell
import de.falkloewert.cameraapp.core.ui.format.ZoomFormatter
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToLong

/** What ends a time lapse by itself (#219): so long filmed, or a video so long. The other one follows from the speed. */
@Immutable
sealed interface TimeLapseLimit {
    fun recordingMs(factor: Double): Long
    fun clipMs(factor: Double): Long

    data class Recording(val ms: Long) : TimeLapseLimit {
        override fun recordingMs(factor: Double) = ms
        override fun clipMs(factor: Double) = TimeLapse.clipDurationMs(ms, factor)
    }

    data class Clip(val ms: Long) : TimeLapseLimit {
        override fun recordingMs(factor: Double) = (ms * factor).roundToLong()
        override fun clipMs(factor: Double) = ms
    }

    /**
     * Both are set and the speed follows from them (#377). [whenFixed] is the limit that counts again once a speed is
     * picked: turning the wheel past „Auto“ and back must not lose anything.
     */
    data class Auto(val recording: Long, val clip: Long, val whenFixed: TimeLapseLimit?) : TimeLapseLimit {
        val factor get() = recording.toDouble() / clip
        override fun recordingMs(factor: Double) = recording
        override fun clipMs(factor: Double) = clip
    }
}

private const val SECOND = 1_000L
private const val MINUTE = 60 * SECOND
private const val HOUR = 60 * MINUTE

/** „Auto“ starts with these where no time was set: half an hour in ten seconds. */
private const val AUTO_RECORDING = 30 * MINUTE
private const val AUTO_CLIP = 10 * SECOND

/**
 * The three tiles of the time-lapse sheet (#217, #219, #377), one sum: recording = speed × video. [steps] are all the
 * wheel has, [stops] the ones in the pill, [marks] those with a big stroke and a number on the wheel: not all of the
 * times, their numbers would run into each other, and one that is no stop where the gap would be wide. The speed counts in times, the others in
 * milliseconds; null is „Auto“ or „no limit“. One of [jokes] pops up at the far end of the wheel.
 */
internal enum class LapseDial(
    val tile: Control, val setting: Control, @param:StringRes val label: Int, @param:ArrayRes val jokes: Int,
    val steps: List<Long?>, val stops: List<Long?>, val marks: List<Long?> = stops,
) {
    SPEED(
        Control.PRO_SPEED, Control.SPEED_SETTING, R.string.pro_speed, R.array.time_lapse_jokes_speed,
        listOf<Long?>(null) + TimeLapse.FACTORS.map(Int::toLong),
        listOf(null, 5, 10, 30, 120, 1800),
    ),
    RECORDING(
        Control.PRO_RECORD_TIME, Control.LENGTH_SETTING, R.string.pro_record_time, R.array.time_lapse_jokes_recording,
        listOf<Long?>(null) + listOf(1, 2, 3, 5, 7, 10, 15, 20, 30, 45).map { it * MINUTE } +
            listOf(60, 90, 120, 180, 240, 360, 480, 720, 1440).map { it * MINUTE },
        listOf(null, 5 * MINUTE, 10 * MINUTE, 30 * MINUTE, HOUR, 8 * HOUR),
        marks = listOf(null, 5 * MINUTE, 30 * MINUTE, 2 * HOUR, 8 * HOUR),
    ),
    CLIP(
        Control.PRO_CLIP_LENGTH, Control.LENGTH_SETTING, R.string.pro_clip_length, R.array.time_lapse_jokes_clip,
        listOf<Long?>(null) + listOf(3, 5, 10, 15, 20, 25, 30, 45, 60, 90, 120, 180, 300).map { it * SECOND },
        listOf(null, 10 * SECOND, 20 * SECOND, 30 * SECOND, MINUTE, 2 * MINUTE),
        marks = listOf(null, 10 * SECOND, 30 * SECOND, 2 * MINUTE),
    ),
    ;

    companion object {
        fun of(tile: Control?): LapseDial? = entries.firstOrNull { it.tile == tile }
    }
}

/** What the time-lapse sheet sets, before the recording. With [TimeLapseLimit.Auto] the [factor] is its result. */
@Immutable
internal data class LapseSetting(val factor: Double, val limit: TimeLapseLimit?) {

    private val auto get() = limit as? TimeLapseLimit.Auto

    /** Where the dial stands; null: „Auto“ or no limit. */
    fun value(dial: LapseDial): Long? = when (dial) {
        LapseDial.SPEED -> if (auto != null) null else factor.roundToLong()
        LapseDial.RECORDING -> limit?.recordingMs(factor)
        LapseDial.CLIP -> limit?.clipMs(factor)
    }

    /** Only the result of the other two: faint in its tile, a time also without a circle in the pill. */
    fun calculated(dial: LapseDial): Boolean = when (dial) {
        LapseDial.SPEED -> auto != null
        LapseDial.RECORDING -> limit is TimeLapseLimit.Clip
        LapseDial.CLIP -> limit is TimeLapseLimit.Recording
    }

    /**
     * The steps that can be picked. „Auto“ needs both times until #220 can end openly, and a recording at least twice as
     * long as the video: below that it is no time lapse.
     */
    fun allowed(dial: LapseDial): IntRange {
        val auto = auto ?: return dial.steps.indices
        if (dial == LapseDial.SPEED) return dial.steps.indices
        val fitting = dial.steps.indices.filter { index ->
            val ms = dial.steps[index] ?: return@filter false
            if (dial == LapseDial.RECORDING) ms >= auto.clip * TimeLapse.RANGE.start else auto.recording >= ms * TimeLapse.RANGE.start
        }
        return fitting.first()..fitting.last()
    }

    /** This with [dial] turned to [value], unchanged if that is not [allowed]. */
    fun with(dial: LapseDial, value: Long?): LapseSetting {
        if (dial.steps.indexOf(value) !in allowed(dial)) return this
        val auto = auto
        return when (dial) {
            LapseDial.SPEED -> when {
                value != null -> LapseSetting(value.toDouble(), if (auto != null) auto.whenFixed else limit)
                auto != null -> this
                else -> of(
                    (limit as? TimeLapseLimit.Recording)?.ms ?: AUTO_RECORDING,
                    (limit as? TimeLapseLimit.Clip)?.ms ?: AUTO_CLIP,
                    whenFixed = limit,
                )
            }
            LapseDial.RECORDING -> if (auto != null && value != null) {
                of(value, auto.clip, TimeLapseLimit.Recording(value))
            } else {
                copy(limit = value?.let(TimeLapseLimit::Recording))
            }
            LapseDial.CLIP -> if (auto != null && value != null) {
                of(auto.recording, value, TimeLapseLimit.Recording(auto.recording))
            } else {
                copy(limit = value?.let(TimeLapseLimit::Clip))
            }
        }
    }

    private fun of(recording: Long, clip: Long, whenFixed: TimeLapseLimit?) =
        TimeLapseLimit.Auto(recording, clip, whenFixed).let { LapseSetting(it.factor, it) }

    /** Where the wheel stands; a calculated value between two steps starts at the nearest. */
    fun step(dial: LapseDial): Int = nearest(dial.steps, value(dial)).coerceIn(allowed(dial))

    /** The pill's stop that is chosen, -1 for a calculated time. */
    fun stop(dial: LapseDial): Int = value(dial).let { if (it != null && calculated(dial)) -1 else nearest(dial.stops, it) }

    /** The stops as they read: like the zoom, a value from the wheel stands in the nearest place. */
    fun shown(dial: LapseDial): List<Long?> =
        dial.stops.mapIndexed { index, stop -> if (index == stop(dial)) value(dial) else stop }

    /** The result while [dial] turns, short: `45× · 30m → 40s`, `30m → 1m`, in Auto `30m → 10s · 180×`. */
    fun result(dial: LapseDial, autoText: String): String {
        val times = limit?.let { "${shortDuration(it.recordingMs(factor))} \u2192 ${shortDuration(it.clipMs(factor))}" }
        return when {
            dial == LapseDial.SPEED && auto != null -> "$autoText · ${speedText(factor)}"
            dial == LapseDial.SPEED -> listOfNotNull(speedText(factor), times).joinToString(" · ")
            auto != null -> "$times · ${speedText(factor)}"
            else -> times ?: NO_LIMIT
        }
    }
}

/** Nearest by ratio, so 1 h is as far from 30 min as from 2 h; null only fits null. */
private fun nearest(values: List<Long?>, value: Long?): Int {
    if (value == null) return values.indexOf(null)
    return values.indices.filter { values[it] != null }
        .minBy { abs(ln(value.coerceAtLeast(1) / values[it]!!.toDouble())) }
}

private val jokeDecks = mutableMapOf<LapseDial, ArrayDeque<String>>()

/** Shuffled once per app run, then in turn: every joke of a [dial] comes before one comes again. */
internal fun nextJoke(dial: LapseDial, jokes: Array<String>): String {
    val deck = jokeDecks.getOrPut(dial) { ArrayDeque(jokes.asList().shuffled()) }
    return deck.removeFirst().also(deck::addLast)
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

/** `30×`, `2.4×`: a calculated speed says more with a decimal while it is small. */
internal fun speedText(factor: Double): String =
    BigDecimal(factor).setScale(if (factor < 10) 1 else 0, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() +
        ZoomFormatter.MULTIPLICATION_SIGN

/** The value in a tile; over a [LapseSetting.calculated] one stands „Auto“. */
internal fun LapseSetting.tileText(dial: LapseDial): String =
    if (dial == LapseDial.SPEED) speedText(factor) else shortDuration(value(dial))

/** The same for TalkBack. */
@Composable
internal fun LapseSetting.spoken(dial: LapseDial): String {
    val value = if (dial == LapseDial.SPEED) spokenSpeed(factor) else spokenTime(value(dial))
    return if (calculated(dial)) stringResource(R.string.time_lapse_calculated, value) else value
}

@Composable
internal fun spokenSpeed(factor: Double): String =
    stringResource(R.string.time_lapse_factor, speedText(factor).dropLast(1))

@Composable
private fun spokenTime(ms: Long?): String = if (ms == null) stringResource(R.string.time_lapse_no_limit) else longDuration(ms)

/** Pill and wheel of one [dial]. What cannot be picked is grey, a tap says why through [onHint]. [onJoke]: turned to the far end. */
@Composable
internal fun LapsePill(
    dial: LapseDial,
    setting: LapseSetting,
    glyphAngle: State<Float>,
    onSet: (Long?) -> Unit,
    onHint: (String) -> Unit,
    onJoke: (() -> String) -> Unit,
) {
    val speed = dial == LapseDial.SPEED
    val auto = stringResource(R.string.time_lapse_auto)
    val jokes = stringArrayResource(dial.jokes)
    val soon = stringResource(R.string.pro_soon)
    val short = stringResource(R.string.time_lapse_too_short)
    fun text(value: Long?) = when {
        !speed -> shortDuration(value)
        value == null -> auto
        else -> speedText(value.toDouble())
    }
    val allowed = setting.allowed(dial)
    val shown = setting.shown(dial)
    val cells = shown.map { value ->
        val step = dial.steps.indexOf(value)
        WheelCell(
            label = text(value),
            description = when {
                !speed -> spokenTime(value)
                value == null -> stringResource(R.string.time_lapse_auto_description)
                else -> spokenSpeed(value.toDouble())
            },
            locked = if (step in allowed) null else if (value == null) soon else short,
            tag = "${dial.setting.name}_${if (speed) value ?: "AUTO" else value?.div(SECOND) ?: "OFF"}",
        )
    }
    StepWheelPill(
        description = stringResource(dial.label),
        state = setting.spoken(dial),
        count = dial.steps.size,
        marks = remember(dial, auto) { dial.marks.associate { dial.steps.indexOf(it) to text(it) } },
        badge = { setting.with(dial, dial.steps[it]).result(dial, auto) },
        step = setting.step(dial),
        allowed = allowed,
        onStep = {
            onSet(dial.steps[it])
            if (it == dial.steps.lastIndex) onJoke { nextJoke(dial, jokes) }
        },
        cells = cells,
        selected = setting.stop(dial),
        onCell = { index -> cells[index].locked?.let(onHint) ?: onSet(shown[index]) },
        glyphAngle = glyphAngle,
    )
}
