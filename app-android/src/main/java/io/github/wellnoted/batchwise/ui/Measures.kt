package io.github.wellnoted.batchwise.ui

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.roundToLong

/** How amounts are shown: metric (grams, millilitres) or imperial (ounces, pounds, fluid ounces). */
enum class WeightUnits(val label: String) {
    GRAMS("Metric"), OUNCES("Imperial");

    companion object {
        /** Kept under its first name so a choice made before the setting existed carries over. */
        private const val META = "weight_units"

        /** This phone's choice; a new phone follows the locale (imperial in the US). */
        fun of(store: io.github.wellnoted.batchwise.data.Store): WeightUnits =
            store.meta(META)?.let { runCatching { valueOf(it) }.getOrNull() }
                ?: if (java.util.Locale.getDefault().country in setOf("US", "LR", "MM")) OUNCES else GRAMS

        fun set(store: io.github.wellnoted.batchwise.data.Store, units: WeightUnits) = store.setMeta(META, units.name)
    }
}

/**
 * Formats an ingredient amount the way meal-prep apps usually do: the weight first,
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

    /**
     * A plain amount in the chosen system, for shopping lists: weights in g/kg or
     * oz/lb, volumes in ml/L or fl oz. Spoons and counts stay as they are.
     */
    fun amount(q: Quantity, units: WeightUnits): String = when (q.unit.dimension) {
        Dimension.MASS -> weight(q.amount * q.unit.toBase, units)
        Dimension.VOLUME -> {
            val ml = q.amount * q.unit.toBase
            when {
                q.unit == MeasureUnit.TSP || q.unit == MeasureUnit.TBSP -> AmountFormat.format(q)
                units == WeightUnits.OUNCES && q.unit in setOf(MeasureUnit.ML, MeasureUnit.L) ->
                    AmountFormat.format(Quantity(ml / MeasureUnit.FL_OZ.toBase, MeasureUnit.FL_OZ))
                units == WeightUnits.GRAMS && q.unit !in setOf(MeasureUnit.ML, MeasureUnit.L) ->
                    if (ml >= 1000) "${AmountFormat.decimal(ml / 1000)} L" else "${AmountFormat.decimal(ml)} ml"
                else -> AmountFormat.format(q)
            }
        }
        Dimension.COUNT -> AmountFormat.format(q)
    }

    /**
     * The unit a line's amount is typed and shown in for [units]: ounces for weights and fluid ounces
     * for millilitres and litres when imperial, grams and millilitres when metric. Spoons and counts
     * stay as they are, and so do cups when imperial.
     */
    fun entryUnit(unit: MeasureUnit, units: WeightUnits): MeasureUnit = when (unit.dimension) {
        Dimension.MASS -> if (units == WeightUnits.OUNCES) MeasureUnit.OZ else MeasureUnit.G
        Dimension.VOLUME -> when {
            unit == MeasureUnit.TSP || unit == MeasureUnit.TBSP -> unit
            units == WeightUnits.OUNCES -> if (unit == MeasureUnit.ML || unit == MeasureUnit.L) MeasureUnit.FL_OZ else unit
            else -> MeasureUnit.ML
        }
        Dimension.COUNT -> unit
    }

    /** [q] in the unit it is typed in (see [entryUnit]). */
    fun toEntry(q: Quantity, units: WeightUnits): Quantity {
        val u = entryUnit(q.unit, units)
        return if (u == q.unit) q else Quantity(q.amount * q.unit.toBase / u.toBase, u)
    }

    /** What was typed, [amount] in the unit [entryUnit] gives, as a quantity in the line's own [lineUnit]. */
    fun fromEntry(amount: Double, lineUnit: MeasureUnit, units: WeightUnits): Quantity {
        val u = entryUnit(lineUnit, units)
        return Quantity(if (u == lineUnit) amount else amount * u.toBase / lineUnit.toBase, lineUnit)
    }

    /** [amount] typed in the phone's weight unit (g, or oz), in grams. */
    fun toGrams(amount: Double, units: WeightUnits): Double = if (units == WeightUnits.OUNCES) amount * G_PER_OZ else amount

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
