package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * One person's share of a batch: [containers] identical portions. [servings]
 * is the multiple of the solved portion in all of them together, and
 * [amounts] what they had of single lines instead (the same as
 * [io.github.wellnoted.batchwise.core.household.Attendee.amounts]): each
 * replaces that line's total for these containers.
 */
data class PersonPortions(
    val personId: String,
    val solution: PortionSolution,
    val containers: Int,
    val servings: Double? = null,
    val amounts: Map<String, Quantity> = emptyMap(),
) {
    init {
        require(containers >= 0) { "negative containers" }
    }
}

data class BatchLine(val name: String, val prep: String?, val total: Quantity?, val totalGrams: Double?)

/**
 * The whole cook: summed ingredient quantities for everyone's portions, plus a
 * packing list of who gets which containers.
 */
data class BatchPlan(val portions: List<PersonPortions>, val lines: List<BatchLine>) {

    val containerCount: Int get() = portions.sumOf { it.containers }

    companion object {
        fun of(portions: List<PersonPortions>, precise: Boolean = false): BatchPlan {
            require(portions.isNotEmpty()) { "no portions" }
            val resolved = portions.first().solution.resolved
            require(portions.all { it.solution.resolved.recipe.id == resolved.recipe.id }) { "portions from different recipes" }

            val lines = resolved.lines.mapIndexed { i, l ->
                val ing = l.ingredient
                val unit = ing.unit
                val raw = portions.sumOf { p -> p.rawFor(i, unit) }
                if (ing.quantity == null || unit == null) {
                    BatchLine(ing.name, ing.prep, null, null)
                } else {
                    val amount = if (precise) raw else SmartRounding.round(raw, unit, ing.role)
                    val q = Quantity(amount, unit)
                    BatchLine(ing.name, ing.prep, q, l.food?.grams(q))
                }
            }
            return BatchPlan(portions, lines)
        }
    }
}

/** Line [i]'s total across these containers, in [unit] (the line's own): what they had of it, else the solved amount. */
private fun PersonPortions.rawFor(i: Int, unit: MeasureUnit?): Double {
    val had = solution.amountFor(i, amounts)
    if (had != null && unit != null) {
        val food = solution.resolved.lines[i].food
        val own = if (had.unit == unit) had.amount else food?.grams(had)?.let { g -> food.grams(Quantity(1.0, unit))?.let { g / it } }
        if (own != null) return own
    }
    return (solution.quantities()[i] ?: 0.0) * (servings ?: containers.toDouble())
}
