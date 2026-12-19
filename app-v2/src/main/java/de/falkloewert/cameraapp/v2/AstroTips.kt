package de.falkloewert.cameraapp.v2

import kotlin.random.Random

/** Pools of the astro tips (#224); each maps to a string-array resource of the same name. */
enum class AstroTipCategory { INFO, ATMOSPHERE, HUMOR, FACT, TIME_START, TIME_MID, TIME_END, EGG }

data class AstroTipCounts(
    val info: Int = 0,
    val atmosphere: Int = 0,
    val humor: Int = 0,
    val fact: Int = 0,
    val timeStart: Int = 0,
    val timeMid: Int = 0,
    val timeEnd: Int = 0,
    val egg: Int = 0,
) {
    fun count(category: AstroTipCategory): Int = when (category) {
        AstroTipCategory.INFO -> info
        AstroTipCategory.ATMOSPHERE -> atmosphere
        AstroTipCategory.HUMOR -> humor
        AstroTipCategory.FACT -> fact
        AstroTipCategory.TIME_START -> timeStart
        AstroTipCategory.TIME_MID -> timeMid
        AstroTipCategory.TIME_END -> timeEnd
        AstroTipCategory.EGG -> egg
    }
}

data class AstroTip(val category: AstroTipCategory, val index: Int)

/**
 * Chooses the astro tips of one exposure (#224): weighted pools (50 % informative/atmospheric, 35 % humor/meta,
 * 12 % facts, 3 % rare easter eggs; plus ~26 % stage tips in the start/middle/end windows), no repetition within
 * one session, one stable choice per tip slot. Pure and injectable random for JVM tests.
 */
class AstroTipPicker(private val random: Random = Random(System.nanoTime())) {
    private val shown = mutableSetOf<AstroTip>()
    private val bySlot = mutableMapOf<Int, AstroTip?>()

    fun reset() {
        shown.clear()
        bySlot.clear()
    }

    /** The tip for [slot] (or null where no pool has anything); [slot] repeats return the same tip. */
    fun tipForSlot(slot: Int, totalMs: Long, counts: AstroTipCounts): AstroTip? {
        if (bySlot.containsKey(slot)) return bySlot[slot]
        val tip = pick(slot, totalMs, counts)
        bySlot[slot] = tip
        return tip
    }

    private fun pick(slot: Int, totalMs: Long, counts: AstroTipCounts): AstroTip? {
        val startMs = slot.coerceAtLeast(0).toLong() * (ASTRO_TIP_SHOW_MS + ASTRO_TIP_HIDE_MS)
        val progress = if (totalMs > 0L) (startMs.toFloat() / totalMs).coerceIn(0f, 1f) else -1f
        val stage = when {
            progress < 0f -> null
            progress <= 0.15f -> AstroTipCategory.TIME_START
            progress >= 0.40f && progress <= 0.65f -> AstroTipCategory.TIME_MID
            progress >= 0.85f -> AstroTipCategory.TIME_END
            else -> null
        }
        var candidates = weightedCandidates(counts, stage)
        if (candidates.isEmpty()) {
            // Only for an exposure longer than all pools: start over so tips keep coming.
            shown.clear()
            candidates = weightedCandidates(counts, stage)
        }
        if (candidates.isEmpty()) return null
        val total = candidates.sumOf { it.second }
        var roll = random.nextInt(total)
        for ((category, weight) in candidates) {
            if (roll < weight) {
                val indices = (0 until counts.count(category)).filter { AstroTip(category, it) !in shown }
                if (indices.isEmpty()) break
                val tip = AstroTip(category, indices[random.nextInt(indices.size)])
                shown += tip
                return tip
            }
            roll -= weight
        }
        return null
    }

    private fun weightedCandidates(counts: AstroTipCounts, stage: AstroTipCategory?): List<Pair<AstroTipCategory, Int>> {
        val list = mutableListOf<Pair<AstroTipCategory, Int>>()
        for (category in BASE_CATEGORIES) {
            if (hasRemaining(counts, category)) list += category to BASE_WEIGHTS.getValue(category)
        }
        if (stage != null && hasRemaining(counts, stage)) list += stage to TIME_WEIGHT
        return list
    }

    private fun hasRemaining(counts: AstroTipCounts, category: AstroTipCategory): Boolean =
        (0 until counts.count(category)).any { AstroTip(category, it) !in shown }

    companion object {
        /** Weights add up to 100: informative + atmospheric 50, humor 35, facts 12, easter eggs 3. */
        val BASE_WEIGHTS: Map<AstroTipCategory, Int> = mapOf(
            AstroTipCategory.INFO to 25,
            AstroTipCategory.ATMOSPHERE to 25,
            AstroTipCategory.HUMOR to 35,
            AstroTipCategory.FACT to 12,
            AstroTipCategory.EGG to 3,
        )
        val BASE_CATEGORIES = listOf(
            AstroTipCategory.INFO,
            AstroTipCategory.ATMOSPHERE,
            AstroTipCategory.HUMOR,
            AstroTipCategory.FACT,
            AstroTipCategory.EGG,
        )
        const val TIME_WEIGHT = 35
    }
}
