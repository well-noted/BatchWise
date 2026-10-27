package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * One person's water tracking: whether the Day screen shows it, the day's
 * goal, and the two containers they add with one tap. Amounts are in ml;
 * the phone shows them in its own units ([Water.format]).
 *
 * On unless the person turns it off: it's a card at the end of the day that
 * changes nothing else, and having it there is what makes people use it.
 */
@Serializable
data class WaterSettings(
    val enabled: Boolean = true,
    /** The day's goal; null follows [suggestedGoalMl]. */
    val goalMl: Double? = null,
    /** The small container, a glass by default. */
    val glassMl: Double = DEFAULT_GLASS,
    /** The big container, a bottle by default. */
    val bottleMl: Double = DEFAULT_BOTTLE,
) {
    /** The goal for [person]: theirs, or the suggestion from their weight. */
    fun goalFor(person: Person?): Double = goalMl ?: suggestedGoalMl(person?.body?.weightKg)

    /** These settings with every value inside its range. */
    fun normalized() = copy(
        goalMl = goalMl?.coerceIn(MIN_GOAL, MAX_GOAL),
        glassMl = glassMl.coerceIn(MIN_CONTAINER, MAX_CONTAINER),
        bottleMl = bottleMl.coerceIn(MIN_CONTAINER, MAX_CONTAINER),
    )

    companion object {
        const val DEFAULT_GLASS = 250.0
        const val DEFAULT_BOTTLE = 500.0
        const val DEFAULT_GOAL = 2500.0
        const val MIN_CONTAINER = 30.0
        const val MAX_CONTAINER = 2000.0
        const val MIN_GOAL = 500.0
        const val MAX_GOAL = 6000.0

        /** A common rule of thumb for drinks in a day: about 35 ml for each kg of body weight. */
        const val ML_PER_KG = 35.0

        /**
         * A goal from body weight ([ML_PER_KG], to the nearest 250 ml, kept
         * between 1.5 and 4 L), or [DEFAULT_GOAL] when the weight isn't known.
         */
        fun suggestedGoalMl(weightKg: Double?): Double {
            if (weightKg == null || weightKg <= 0) return DEFAULT_GOAL
            return ((weightKg * ML_PER_KG / 250).roundToLong() * 250.0).coerceIn(1500.0, 4000.0)
        }
    }
}

/**
 * The water [personId] logged on [date]: each add in ml, in the order they
 * were added, so the last one can be taken off. Water has no calories and
 * isn't part of anyone's nutrition (see [io.github.wellnoted.batchwise.core.state.Change.AddWater]).
 */
@Serializable
data class WaterDay(val personId: String, val date: IsoDate, val addsMl: List<Double>) {
    init {
        requireIsoDate(date)
        require(addsMl.size <= Water.MOST_ADDS) { "at most ${Water.MOST_ADDS} adds of water a day" }
        require(addsMl.all { Water.validAdd(it) }) { "an add of water is more than 0 and at most ${Water.MOST_ML.toLong()} ml" }
    }

    val key: String get() = "$personId:$date"
    val totalMl: Double get() = addsMl.sum()
}

/** Water amounts the way people say them, and adding up what was logged. */
object Water {
    /** The most one add can be. */
    const val MOST_ML = 5000.0

    /** The most adds one person's day keeps. */
    const val MOST_ADDS = 200

    const val ML_PER_FL_OZ = 29.5735295625

    fun validAdd(ml: Double) = ml > 0 && ml.isFinite() && ml <= MOST_ML

    /** What [personId] logged on [date], in ml. */
    fun totalMl(water: List<WaterDay>, personId: String, date: IsoDate): Double =
        water.firstOrNull { it.personId == personId && it.date == date }?.totalMl ?: 0.0

    /** "250 ml", "2.5 L"; "8 fl oz" when [imperial]. */
    fun format(ml: Double, imperial: Boolean): String = if (imperial) "${number(ml / ML_PER_FL_OZ, 0)} fl oz" else if (ml >= 1000) "${number(ml / 1000, 2)} L" else "${number(ml, 0)} ml"

    /** "1.25 of 2.5 L", "40 of 85 fl oz": the day's progress, in the goal's unit. */
    fun progress(ml: Double, goalMl: Double, imperial: Boolean): String = when {
        imperial -> "${number(ml / ML_PER_FL_OZ, 0)} of ${format(goalMl, true)}"
        goalMl >= 1000 -> "${number(ml / 1000, 2)} of ${format(goalMl, false)}"
        else -> "${number(ml, 0)} of ${format(goalMl, false)}"
    }

    /**
     * An amount in [unit] as ml: ml, l (litres), fl_oz (fluid ounces) or cup,
     * also by their usual names. Plain "oz" is fluid ounces: it's water. Null
     * for a unit that isn't one of them.
     */
    fun toMl(amount: Double, unit: String): Double? {
        val u = unit.trim().lowercase().replace('_', ' ')
        val m = (if (u == "oz" || u == "ounce" || u == "ounces") MeasureUnit.FL_OZ else MeasureUnit.parse(u))
            ?.takeIf { it in setOf(MeasureUnit.ML, MeasureUnit.L, MeasureUnit.FL_OZ, MeasureUnit.CUP) } ?: return null
        return amount * m.toBase
    }

    /** [x] to at most [decimals] places, without trailing zeros. */
    private fun number(x: Double, decimals: Int): String {
        var scale = 1L
        repeat(decimals) { scale *= 10 }
        val n = (x * scale).roundToLong()
        val whole = n / scale
        val frac = abs(n % scale)
        if (frac == 0L) return whole.toString()
        return "$whole." + frac.toString().padStart(decimals, '0').trimEnd('0')
    }
}
