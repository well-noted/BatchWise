package io.github.wellnoted.batchwise.ui

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.roundToLong

/** How weights are shown: metric grams or US ounces. */
enum class WeightUnits { GRAMS, OUNCES }

/**
 * Formats an ingredient amount the way another meal-prep app does: the weight first,
 * then a kitchen measure in brackets, e.g. "310 g (1½ cups)" or
 * "10.9 oz (1½ cups)". Count and volume lines keep their own unit first.
 */
object Measures {
    private const val G_PER_OZ = 28.349523125

    fun format(q: Quantity, food: Food?, units: WeightUnits): String {
        val grams = food?.grams(q) ?: if (q.unit.dimension == Dimension.MASS) q.amount * q.unit.toBase else null
        return when (q.unit.dimension) {
            Dimension.MASS -> {
                val weight = weight(grams!!, units)
                kitchen(food, grams)?.let { "$weight ($it)" } ?: weight
            }
            Dimension.VOLUME -> {
                val primary = if (units == WeightUnits.OUNCES && q.unit in setOf(MeasureUnit.ML, MeasureUnit.L)) {
                    AmountFormat.format(Quantity(q.amount * q.unit.toBase / MeasureUnit.FL_OZ.toBase, MeasureUnit.FL_OZ))
                } else AmountFormat.format(q)
                grams?.let { "$primary (${weight(it, units)})" } ?: primary
            }
            Dimension.COUNT -> {
                val primary = AmountFormat.format(q)
                grams?.let { "$primary (${weight(it, units)})" } ?: primary
            }
        }
    }

    fun weight(grams: Double, units: WeightUnits): String = when (units) {
        WeightUnits.GRAMS -> if (grams >= 1000) "${AmountFormat.decimal(grams / 1000)} kg" else "${AmountFormat.decimal(grams)} g"
        WeightUnits.OUNCES -> {
            val oz = grams / G_PER_OZ
            if (oz >= 16) "${oneDecimal(oz / 16)} lb" else "${oneDecimal(oz)} oz"
        }
    }

    private fun oneDecimal(x: Double): String {
        val tenths = (x * 10).roundToLong()
        return "${tenths / 10}.${tenths % 10}"
    }

    /** A kitchen measure for a weight: a count of items when the food has one, otherwise cups, tablespoons or teaspoons. */
    fun kitchen(food: Food?, grams: Double): String? {
        if (food == null || grams <= 0) return null
        food.unitWeightsG[MeasureUnit.ITEM.key]?.takeIf { it > 0 }?.let { per ->
            val n = quarter(grams / per)
            if (n > 0) return AmountFormat.number(n, true)
        }
        val density = food.densityGPerMl ?: return null
        val ml = grams / density
        val cups = ml / MeasureUnit.CUP.toBase
        val tbsp = ml / MeasureUnit.TBSP.toBase
        val tsp = ml / MeasureUnit.TSP.toBase
        return when {
            cups >= 0.25 -> AmountFormat.format(Quantity(quarter(cups), MeasureUnit.CUP))
            tbsp >= 1 -> AmountFormat.format(Quantity(half(tbsp), MeasureUnit.TBSP))
            tsp >= 0.125 -> AmountFormat.format(Quantity(eighth(tsp), MeasureUnit.TSP))
            else -> null
        }
    }

    private fun quarter(x: Double) = (x * 4).roundToLong() / 4.0
    private fun half(x: Double) = (x * 2).roundToLong() / 2.0
    private fun eighth(x: Double) = (x * 8).roundToLong() / 8.0
}
