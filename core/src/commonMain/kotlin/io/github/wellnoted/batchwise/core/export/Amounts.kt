package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem

/** An amount of one ingredient, added up from lines in any compatible units, as it is shown. */
data class Combined(
    val amount: Double,
    val unit: String,
    /** Grams of all of it; null when any part has no known weight. */
    val grams: Double?,
)

/** One ingredient's total over some meals: a measured amount per kind of unit, or just a note when nothing was measured. */
data class IngredientTotal(
    val ingredient: String,
    val amounts: List<Combined>,
    /** How many meals use it. */
    val meals: Int,
    /** "to taste" and the like, from lines that had no amount. */
    val note: String,
)

/**
 * Adds up amounts of an ingredient across lines, whatever units the recipes wrote them in. Teaspoons, tablespoons and
 * cups of cumin become one amount in the unit that reads best; weights add in grams. An ingredient measured both by
 * weight and by count ("2 eggs" and "100 g egg") stays two amounts, since they can't be added without a weight per item.
 */
object Amounts {
    /** Which lines can be added together: all weights, all volumes, or the same counted unit. */
    private fun kind(q: Quantity): String = when (q.unit.dimension) {
        Dimension.MASS -> "mass"
        Dimension.VOLUME -> "volume"
        Dimension.COUNT -> "count:" + q.unit.symbol
    }

    /**
     * The lines of one ingredient that can be added together. Weights, volumes and each counted unit are groups of their own;
     * but when an ingredient is measured by weight in one place and by volume in another and every line's weight is known,
     * they are all added as weight (a cup of rice and 400 g of rice).
     */
    private fun groups(measured: List<LineRow>): List<List<LineRow>> {
        val byKind = measured.groupBy { kind(it.quantity!!) }
        val weightAndVolume = byKind.keys.toSet() == setOf("mass", "volume")
        return if (weightAndVolume && measured.all { it.grams != null }) listOf(measured) else byKind.values.toList()
    }

    /** The amount of every line in [lines] (all with a quantity), in the unit that reads best for [system]. */
    private fun sum(lines: List<LineRow>, system: UnitSystem): Combined {
        val first = lines.first().quantity!!
        val mixed = lines.map { kind(it.quantity!!) }.distinct().size > 1
        val base = if (mixed) lines.sumOf { it.grams!! } else lines.sumOf { it.quantity!!.let { q -> q.amount * q.unit.toBase } }
        val grams = if (lines.all { it.grams != null }) lines.sumOf { it.grams!! } else null
        val (amount, unit) = if (mixed) massShown(base, system) else when (first.unit.dimension) {
            Dimension.MASS -> massShown(base, system)
            Dimension.VOLUME -> volumeShown(base, system)
            Dimension.COUNT -> base to first.unit.symbol
        }
        return Combined(amount, unit, grams)
    }

    private fun massShown(grams: Double, system: UnitSystem): Pair<Double, String> = when {
        system == UnitSystem.METRIC -> if (grams >= 1000) grams / 1000 to "kg" else grams to "g"
        grams / MeasureUnit.OZ.toBase >= 16 -> grams / MeasureUnit.LB.toBase to "lb"
        else -> grams / MeasureUnit.OZ.toBase to "oz"
    }

    private fun volumeShown(ml: Double, system: UnitSystem): Pair<Double, String> = when {
        system == UnitSystem.METRIC -> if (ml >= 1000) ml / 1000 to "l" else ml to "ml"
        ml < MeasureUnit.TBSP.toBase -> ml / MeasureUnit.TSP.toBase to "tsp"
        ml < MeasureUnit.CUP.toBase / 4 -> ml / MeasureUnit.TBSP.toBase to "tbsp"
        else -> ml / MeasureUnit.CUP.toBase to "cup"
    }

    /** Each ingredient added up over [lines] (by name, ignoring case), in name order. */
    fun totals(lines: List<LineRow>, system: UnitSystem): List<IngredientTotal> =
        lines.groupBy { it.ingredient.trim().lowercase() }.values.map { group ->
            val measured = group.filter { it.quantity != null }
            val amounts = groups(measured).map { sum(it, system) }
            IngredientTotal(
                group.first().ingredient.trim(), amounts, group.map { it.entryId }.distinct().size,
                if (measured.isNotEmpty()) "" else group.mapNotNull { it.prep?.takeIf { p -> p.isNotBlank() } }.distinct().joinToString("; "),
            )
        }.sortedBy { it.ingredient.lowercase() }

    /** One meal's ingredients added up over everyone eating it, with who that is. */
    class MealIngredient(val line: LineRow, val amount: Combined?, val people: List<String>)

    /** For each meal, each ingredient added up over the people at it (a line per kind of unit), in the meal's own order. */
    fun byMeal(lines: List<LineRow>, system: UnitSystem): List<MealIngredient> =
        lines.groupBy { it.entryId }.values.flatMap { meal ->
            meal.groupBy { it.ingredient.trim().lowercase() + "|" + (it.prep ?: "") }.values.flatMap { group ->
                val first = group.first()
                val people = group.map { it.person }.distinct()
                val measured = group.filter { it.quantity != null }
                if (measured.isEmpty()) listOf(MealIngredient(first, null, people))
                else groups(measured).map { MealIngredient(it.first(), sum(it, system), it.map { l -> l.person }.distinct()) }
            }
        }
}
