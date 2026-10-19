package io.github.wellnoted.batchwise.core.nutrition

import kotlinx.serialization.Serializable

/**
 * A bundle of nutrient amounts. Used both "per 100 g" on foods and as absolute
 * totals for portions and recipes.
 */
@Serializable
data class Nutrients(
    val kcal: Double = 0.0,
    val proteinG: Double = 0.0,
    val fatG: Double = 0.0,
    val carbsTotalG: Double = 0.0,
    val fiberG: Double = 0.0,
    val sugarG: Double = 0.0,
    val sodiumMg: Double = 0.0,
    val satFatG: Double = 0.0,
) {
    val netCarbsG: Double get() = (carbsTotalG - fiberG).coerceAtLeast(0.0)

    /** Energy implied by the macros (Atwater general factors, 4/4/9). */
    val atwaterKcal: Double get() = proteinG * 4 + carbsTotalG * 4 + fatG * 9

    operator fun plus(o: Nutrients) = Nutrients(
        kcal + o.kcal, proteinG + o.proteinG, fatG + o.fatG, carbsTotalG + o.carbsTotalG,
        fiberG + o.fiberG, sugarG + o.sugarG, sodiumMg + o.sodiumMg, satFatG + o.satFatG,
    )

    operator fun times(k: Double) = Nutrients(
        kcal * k, proteinG * k, fatG * k, carbsTotalG * k,
        fiberG * k, sugarG * k, sodiumMg * k, satFatG * k,
    )

    operator fun div(k: Double) = times(1.0 / k)

    companion object {
        val ZERO = Nutrients()

        fun sum(items: Iterable<Nutrients>): Nutrients = items.fold(ZERO) { acc, n -> acc + n }
    }
}
