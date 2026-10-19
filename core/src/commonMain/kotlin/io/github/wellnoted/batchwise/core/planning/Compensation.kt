package io.github.wellnoted.batchwise.core.planning

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

@Serializable
enum class CompensationMode {
    OFF,

    /** Each day's surplus or deficit is spread over the next [CompensationSettings.spreadDays] open days. */
    ROLLING,

    /** Days share one budget for the window. Open days absorb whatever the settled days used. */
    WINDOW_BUDGET,
}

@Serializable
data class CompensationSettings(
    val mode: CompensationMode = CompensationMode.ROLLING,
    val spreadDays: Int = 3,
    /** The largest change to any single day, as a fraction of that day's base. */
    val maxDailyAdjust: Double = 0.15,
    /** Ignore differences smaller than this many kcal. */
    val deadbandKcal: Double = 50.0,
) {
    init {
        require(spreadDays >= 1) { "spreadDays must be ≥ 1" }
        require(maxDailyAdjust >= 0) { "maxDailyAdjust must be ≥ 0" }
    }
}

/**
 * One day in a compensation window.
 *
 * @property baseKcal the target after the day template (0 on a fast day).
 * @property settledKcal what was actually eaten (or locked in as planned).
 *   Null means the day is still open and can absorb adjustments.
 */
data class CompensationDay(val baseKcal: Double, val settledKcal: Double? = null)

data class CompensationResult(
    /** The adjusted target for each day. Settled days keep their base. */
    val adjustedKcal: List<Double>,
    /** The kcal that couldn't be absorbed within the caps. Positive means still over. */
    val unabsorbedKcal: Double,
)

/** Turns over- and under-eating on settled days into adjusted targets for open days. */
object Compensation {

    fun apply(days: List<CompensationDay>, settings: CompensationSettings): CompensationResult {
        val adjusted = days.map { it.baseKcal }.toMutableList()
        if (settings.mode == CompensationMode.OFF) return CompensationResult(adjusted, 0.0)

        // How much each open day can still move, in each direction.
        val room = days.map { if (it.settledKcal == null) it.baseKcal * settings.maxDailyAdjust else 0.0 }
        val used = DoubleArray(days.size)
        var unabsorbed = 0.0

        // Each open day may move within [-room, +room] in total.
        fun capacity(i: Int, dir: Double) = room[i] - dir * used[i]

        fun absorb(debt: Double, targets: List<Int>): Double {
            // Water-filling: share the debt evenly, then push leftovers to days with room left.
            // Positive debt (overate) lowers targets, and negative debt raises them.
            var remaining = abs(debt)
            val dir = -sign(debt)
            var open = targets.filter { capacity(it, dir) > 1e-9 && days[it].baseKcal > 0 }
            while (remaining > 1e-9 && open.isNotEmpty()) {
                val share = remaining / open.size
                for (i in open) {
                    val take = min(share, capacity(i, dir))
                    used[i] += dir * take
                    remaining -= take
                }
                open = open.filter { capacity(it, dir) > 1e-9 }
            }
            return remaining * sign(debt)
        }

        when (settings.mode) {
            CompensationMode.ROLLING -> days.forEachIndexed { i, d ->
                val settled = d.settledKcal ?: return@forEachIndexed
                val debt = settled - d.baseKcal
                if (abs(debt) < settings.deadbandKcal) return@forEachIndexed
                val next = ((i + 1) until days.size).filter { days[it].settledKcal == null && days[it].baseKcal > 0 }
                    .take(settings.spreadDays)
                unabsorbed += absorb(debt, next)
            }
            CompensationMode.WINDOW_BUDGET -> {
                val debt = days.sumOf { d -> d.settledKcal?.let { it - d.baseKcal } ?: 0.0 }
                if (abs(debt) >= settings.deadbandKcal) {
                    unabsorbed += absorb(debt, days.indices.filter { days[it].settledKcal == null })
                }
            }
            CompensationMode.OFF -> Unit
        }

        for (i in days.indices) adjusted[i] += used[i]
        return CompensationResult(adjusted, unabsorbed)
    }
}
