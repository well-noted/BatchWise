package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.household.PortionAmounts
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.MeasureUnit.*
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Rounds scaled quantities to amounts a person would actually measure: whole
 * eggs, ¼ tsp, 5 g of chicken. Precise mode skips this and shows raw grams.
 */
object SmartRounding {

    /** The measuring step for an amount in a unit. */
    fun step(amount: Double, unit: MeasureUnit, role: Role): Double = when (unit) {
        G -> when {
            amount < 10 -> 1.0
            amount < 100 -> if (role == Role.FLAVOR) 1.0 else 5.0
            amount < 1000 -> 10.0
            else -> 25.0
        }
        KG -> 0.05
        MG -> 1.0
        OZ -> if (amount < 4) 0.25 else 0.5
        LB -> 0.05
        ML -> when {
            amount < 20 -> 1.0
            amount < 100 -> 5.0
            else -> 10.0
        }
        L -> 0.05
        TSP -> if (amount < 1) 0.125 else 0.25
        TBSP -> 0.5
        CUP -> if (amount < 1) 0.125 else 0.25
        FL_OZ -> 0.5
        ITEM, PIECE -> if (amount < 3) 0.5 else 1.0
        CLOVE, SLICE, LEAF, CAN, PINCH -> 1.0
    }

    fun round(amount: Double, unit: MeasureUnit, role: Role): Double {
        if (amount <= 0) return 0.0
        val step = step(amount, unit, role)
        val rounded = (amount / step).roundToLong() * step
        // Never round a present ingredient away entirely.
        return if (rounded == 0.0) step else rounded
    }
}

data class RoundedLine(val name: String, val quantity: Quantity?, val prep: String?, val grams: Double?)

data class RoundedPortion(
    val solution: PortionSolution,
    val lines: List<RoundedLine>,
    /** Nutrients recomputed from the rounded amounts. */
    val nutrients: Nutrients,
    val precise: Boolean,
)

/**
 * The portion as measured: rounded amounts times [servings], and nutrients
 * from those. [amounts] are what the person actually had of single lines
 * (see [io.github.wellnoted.batchwise.core.household.Attendee.amounts]); each
 * replaces its line's amount as given, neither rounded nor multiplied by
 * [servings]. Amounts that don't fit their line are ignored.
 */
fun PortionSolution.rounded(precise: Boolean = false, servings: Double = 1.0, amounts: Map<String, Quantity> = emptyMap()): RoundedPortion {
    val quantities = quantities()
    val solved = resolved.lines.mapIndexed { i, l ->
        val ing = l.ingredient
        val unit = ing.unit
        val raw = quantities[i]?.times(servings)
        if (raw == null || unit == null) return@mapIndexed RoundedLine(ing.name, null, ing.prep, null)
        val amount = if (precise) raw else SmartRounding.round(raw, unit, ing.role)
        val q = Quantity(amount, unit)
        RoundedLine(ing.name, q, ing.prep, l.food?.grams(q))
    }
    val actual = resolved.lines.indices.map { i -> amountFor(i, amounts) }
    val lines = solved.mapIndexed { i, line ->
        val q = actual[i] ?: return@mapIndexed line
        line.copy(quantity = q, grams = resolved.lines[i].food?.grams(q))
    }
    val nutrients = if (basis.basis == NutritionBasis.DECLARED) {
        // Unlinked lines carry no nutrition of their own, so the stated numbers stand,
        // moved by the difference each linked line someone changed makes.
        resolved.lines.indices.fold(this.nutrients * servings) { acc, i ->
            val food = resolved.lines[i].food
            val now = lines[i].grams
            val was = solved[i].grams
            if (actual[i] == null || food == null || now == null || was == null) acc
            else acc + food.nutrientsFor(now) + food.nutrientsFor(was) * -1.0
        }
    } else {
        Nutrients.sum(
            resolved.lines.mapIndexed { i, l ->
                val g = lines[i].grams
                if (l.food != null && g != null) l.food.nutrientsFor(g) else Nutrients.ZERO
            },
        )
    }
    return RoundedPortion(this, lines, nutrients, precise)
}

/** Line [i]'s amount from [amounts], when there is one and it fits the line. */
internal fun PortionSolution.amountFor(i: Int, amounts: Map<String, Quantity>): Quantity? {
    if (amounts.isEmpty()) return null
    val q = amounts[PortionAmounts.key(i)] ?: return null
    val line = resolved.lines[i]
    return q.takeIf { PortionAmounts.fits(line.ingredient, line.food, it) }
}

object AmountFormat {
    private val FRACTIONS = listOf(
        0.125 to "⅛", 0.25 to "¼", 1.0 / 3 to "⅓", 0.375 to "⅜", 0.5 to "½",
        0.625 to "⅝", 2.0 / 3 to "⅔", 0.75 to "¾", 0.875 to "⅞",
    )

    private val FRACTION_UNITS = setOf(TSP, TBSP, CUP, ITEM, PIECE, OZ, LB, CLOVE, SLICE, CAN, FL_OZ)

    /** Formats "1½ tsp", "250 g" or "0.4 g". Uses fractions for kitchen units and decimals for metric. */
    fun format(q: Quantity): String {
        val n = number(q.amount, q.unit in FRACTION_UNITS)
        val label = unitLabel(q.unit, q.amount)
        return if (label.isEmpty()) n else "$n $label"
    }

    fun unitLabel(u: MeasureUnit, amount: Double): String {
        val many = amount > 1
        return when (u) {
            ITEM -> ""
            LEAF -> if (many) "leaves" else "leaf"
            PINCH -> if (many) "pinches" else "pinch"
            CLOVE, SLICE, CAN, CUP, PIECE -> u.symbol + if (many) "s" else ""
            else -> u.symbol
        }
    }

    fun number(x: Double, fractions: Boolean): String {
        if (fractions) {
            val whole = floor(x)
            val frac = x - whole
            if (frac < 0.03) return whole.toLong().toString()
            if (frac > 0.97) return (whole + 1).toLong().toString()
            FRACTIONS.firstOrNull { abs(it.first - frac) < 0.03 }?.let { (_, sym) ->
                return if (whole == 0.0) sym else "${whole.toLong()}$sym"
            }
        }
        return decimal(x)
    }

    fun decimal(x: Double): String {
        if (abs(x - x.roundToLong()) < 0.05 || abs(x) >= 100) return x.roundToLong().toString()
        val tenths = (x * 10).roundToLong()
        return "${tenths / 10}.${abs(tenths % 10)}"
    }
}
