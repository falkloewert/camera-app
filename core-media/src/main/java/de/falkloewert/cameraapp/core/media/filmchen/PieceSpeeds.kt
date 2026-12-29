package de.falkloewert.cameraapp.core.media.filmchen

import kotlin.math.abs

/**
 * How fast a piece from [startMs] until [endMs] of its clip runs: at [rate] from [from] until [to], at [outside] before and
 * after. [outside] null = at [rate] all along. Rates are those of the file. Clip times are places in the clip, film times
 * count from the piece's start; both are not rounded, so there and back again is the same place.
 */
data class PieceSpeeds(val startMs: Long, val endMs: Long, val rate: Double, val from: Long, val to: Long, val outside: Double?) {
    private val around = outside ?: rate
    private val leadMs = (from - startMs) / around
    private val rangeMs = (to - from) / rate

    /** What the whole piece takes in the film. */
    val filmMs: Double = if (outside == null) (endMs - startMs) / rate else leadMs + rangeMs + (endMs - to) / around

    /** Fastest of all, for what a device can still play. */
    val fastest: Double get() = maxOf(rate, around)
    val slowest: Double get() = minOf(rate, around)

    /** The rate at a clip time; a change belongs to what follows it. */
    fun rateAt(clipMs: Double): Double = if (clipMs >= from && clipMs < to) rate else around

    /** The clip time of the next change after [clipMs], null = none any more. */
    fun nextChange(clipMs: Double): Long? = when {
        outside == null -> null
        clipMs < from -> from
        clipMs < to && to < endMs -> to
        else -> null
    }

    fun filmAt(clipMs: Double): Double = when {
        outside == null -> (clipMs - startMs) / rate
        clipMs <= from -> (clipMs - startMs) / around
        clipMs <= to -> leadMs + (clipMs - from) / rate
        else -> leadMs + rangeMs + (clipMs - to) / around
    }

    fun clipAt(filmMs: Double): Double = when {
        outside == null -> startMs + filmMs * rate
        filmMs <= leadMs -> startMs + filmMs * around
        filmMs <= leadMs + rangeMs -> from + (filmMs - leadMs) * rate
        else -> to + (filmMs - leadMs - rangeMs) * around
    }

    companion object {
        /** [range] cut to the piece; one beside it leaves the whole piece in real time. */
        fun of(startMs: Long, outMs: Long, rate: Double, range: SpeedRange?): PieceSpeeds {
            val end = maxOf(startMs, outMs)
            val whole = PieceSpeeds(startMs, end, rate, startMs, end, null)
            val outside = range?.let { FilmchenEdit.effectiveRate(it.realTimeRate, speed = 1) } ?: return whole
            if (abs(outside - rate) < FilmchenEdit.RATE_TOLERANCE) return whole
            val from = range.startMs.coerceIn(startMs, end)
            val to = range.endMs.coerceIn(from, end)
            return when {
                from == startMs && to == end -> whole
                from == to -> whole.copy(rate = outside)
                else -> PieceSpeeds(startMs, end, rate, from, to, outside)
            }
        }
    }
}
