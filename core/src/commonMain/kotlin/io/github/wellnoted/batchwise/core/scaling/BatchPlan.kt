package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.units.Quantity

/** One person's share of a batch: [containers] identical portions. */
data class PersonPortions(val personId: String, val solution: PortionSolution, val containers: Int) {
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
                val raw = portions.sumOf { p -> (p.solution.quantities()[i] ?: 0.0) * p.containers }
                val unit = ing.unit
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
