package io.github.wellnoted.batchwise.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The maths behind the portion ring, with no Compose in it. A portion is a number: 1.0 is the portion
 * sized to someone's targets. The ring shows it as laps: the first lap (0 to 100%) in one colour, a
 * second lap (100% to [MAX]) over it in another. Turns are fractions of a circle, 0 at the top, clockwise.
 */
object PortionRingModel {
    const val MIN = 0.1
    const val MAX = 2.0

    /** Everyday steps while dragging. */
    const val STEP = 0.05

    /** Dragging this close to 100% sticks to it (and ticks). */
    const val MAGNET = 0.03

    /** The turn (0 until 1, clockwise from the top) that a touch at ([dx], [dy]) from the ring's centre points at; y grows downward. */
    fun turnOf(dx: Float, dy: Float): Double {
        val a = atan2(dx.toDouble(), -dy.toDouble()) / (2 * PI)
        return if (a < 0) a + 1 else a
    }

    /**
     * The value a handle dragged to [turn] means, given where it was ([current]). The handle moves the
     * short way round, so passing the top upward goes from the first lap into the second and back, and
     * a drag past empty or past [MAX] stops there instead of jumping to the other end.
     */
    fun valueAt(turn: Double, current: Double): Double {
        val here = current - floor(current)
        // Exactly on a whole lap the handle is at the top, which is turn 0.
        var delta = turn - here
        if (delta > 0.5) delta -= 1.0
        if (delta < -0.5) delta += 1.0
        return (current + delta).coerceIn(MIN, MAX)
    }

    /** The nearest sensible value: 100% when close, else the nearest [STEP]. */
    fun snap(value: Double): Double {
        val v = value.coerceIn(MIN, MAX)
        if (abs(v - 1.0) <= MAGNET) return 1.0
        return ((v / STEP).roundToInt() * STEP).coerceIn(MIN, MAX).let { (it * 1000).roundToInt() / 1000.0 }
    }

    /** True when going from [from] to [to] lands on 100% (for a tick). */
    fun crossedHundred(from: Double, to: Double) = to == 1.0 && from != 1.0

    /** How much of the first lap is filled, 0 to 1. */
    fun firstLap(value: Double): Double = min(value, 1.0).coerceAtLeast(0.0)

    /** How much of the second lap is filled, 0 to 1. */
    fun secondLap(value: Double): Double = (value - 1.0).coerceIn(0.0, 1.0)

    /** The turn the handle sits at: the end of the lap it is on (the top at exactly 100%). */
    fun handleTurn(value: Double): Double = if (value <= 1.0) value else value - 1.0

    /** "75%" */
    fun percentText(value: Double) = "${(value * 100).roundToInt()}%"

    /** How much one tap of an ingredient's stepper changes [amount] (as shown): whole counts for things counted, else about a tenth, to a round number. */
    fun stepFor(amount: Double, counted: Boolean): Double {
        if (counted) return 1.0
        val tenth = amount / 10
        return listOf(0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 25.0, 50.0, 100.0).minByOrNull { abs(it - tenth) }!!
    }

    /** One nudge up or down by [STEP], snapped and held to the limits. */
    fun nudge(value: Double, up: Boolean) = snap(value + if (up) STEP else -STEP)
}

/**
 * Whole-meal scale and single-ingredient amounts, combined into one number for the ring.
 * [lines] are the meal at 1× with no changes; [restKcal] is whatever calories are not in a line
 * (a recipe sized from stated nutrition). Overrides replace a line's amount outright (line index to
 * amount in the line's own unit); the scale does not touch them, as in the stored data.
 */
class PortionMix(val lines: List<Line>, private val restKcal: Double = 0.0) {
    /** [planned] is the amount at 1× (null when the line has none), [kcal] what that amount holds. */
    class Line(val planned: Double?, val kcal: Double)

    /** Calories of the meal at 1× and unchanged. */
    val baseKcal: Double = lines.sumOf { it.kcal } + restKcal

    /** What line [i] comes to at [scale], with the [overrides] given. */
    fun amount(i: Int, scale: Double, overrides: Map<Int, Double>): Double? =
        overrides[i] ?: lines[i].planned?.times(scale)

    fun kcal(scale: Double, overrides: Map<Int, Double>): Double =
        restKcal * scale + lines.indices.sumOf { i ->
            val l = lines[i]
            val o = overrides[i]
            when {
                o == null -> l.kcal * scale
                l.planned != null && l.planned > 0 -> l.kcal * o / l.planned
                else -> 0.0
            }
        }

    /** The total as a multiple of the unchanged meal: what the ring shows. */
    fun value(scale: Double, overrides: Map<Int, Double>): Double =
        if (baseKcal <= 0) scale else kcal(scale, overrides) / baseKcal

    /**
     * The scale that makes the total [target] times the unchanged meal while the overrides stay as set,
     * or null when nothing is left for the scale to move (every calorie is in a changed line).
     */
    fun scaleFor(target: Double, overrides: Map<Int, Double>): Double? {
        val fixed = kcal(0.0, overrides)
        val perScale = kcal(1.0, overrides) - fixed
        if (perScale <= 1e-9) return null
        return ((target * baseKcal - fixed) / perScale).coerceAtLeast(0.0)
    }
}
