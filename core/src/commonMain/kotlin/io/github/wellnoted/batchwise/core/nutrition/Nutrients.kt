package io.github.wellnoted.batchwise.core.nutrition

import kotlinx.serialization.Serializable

@Serializable
enum class Nutrient { KCAL, PROTEIN, FAT, CARBS, FIBER, SUGAR, SODIUM, SAT_FAT }

/**
 * A bundle of nutrient amounts. Used both "per 100 g" on foods and as absolute
 * totals for portions and recipes.
 *
 * Values in [missing] are unknown, not zero: the source didn't report them
 * (e.g. USDA has no fiber figure for some foods). The stored number is then 0
 * and only a lower bound. Sums carry the flag forward, so a recipe with one
 * unknown-fiber ingredient reports its fiber as "at least".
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
    val missing: Set<Nutrient> = emptySet(),
) {
    val netCarbsG: Double get() = (carbsTotalG - fiberG).coerceAtLeast(0.0)

    /** Energy implied by the macros (Atwater general factors, 4/4/9) using total carbohydrate. */
    val atwaterKcal: Double get() = proteinG * 4 + carbsTotalG * 4 + fatG * 9

    /** As [atwaterKcal] but with net carbs. Labels that exclude fiber energy (like some meal-prep apps') match this one better. */
    val atwaterNetKcal: Double get() = proteinG * 4 + netCarbsG * 4 + fatG * 9

    fun isKnown(n: Nutrient) = n !in missing

    operator fun plus(o: Nutrients) = Nutrients(
        kcal + o.kcal, proteinG + o.proteinG, fatG + o.fatG, carbsTotalG + o.carbsTotalG,
        fiberG + o.fiberG, sugarG + o.sugarG, sodiumMg + o.sodiumMg, satFatG + o.satFatG,
        missing + o.missing,
    )

    operator fun times(k: Double) = Nutrients(
        kcal * k, proteinG * k, fatG * k, carbsTotalG * k,
        fiberG * k, sugarG * k, sodiumMg * k, satFatG * k,
        missing,
    )

    operator fun div(k: Double) = times(1.0 / k)

    companion object {
        val ZERO = Nutrients()

        fun sum(items: Iterable<Nutrients>): Nutrients = items.fold(ZERO) { acc, n -> acc + n }

        /** Builds nutrients from nullable source values. A null becomes 0 and is marked missing. */
        fun of(
            kcal: Double?, proteinG: Double?, fatG: Double?, carbsTotalG: Double?,
            fiberG: Double? = null, sugarG: Double? = null, sodiumMg: Double? = null, satFatG: Double? = null,
        ): Nutrients {
            val values = mapOf(
                Nutrient.KCAL to kcal, Nutrient.PROTEIN to proteinG, Nutrient.FAT to fatG, Nutrient.CARBS to carbsTotalG,
                Nutrient.FIBER to fiberG, Nutrient.SUGAR to sugarG, Nutrient.SODIUM to sodiumMg, Nutrient.SAT_FAT to satFatG,
            )
            return Nutrients(
                kcal ?: 0.0, proteinG ?: 0.0, fatG ?: 0.0, carbsTotalG ?: 0.0,
                fiberG ?: 0.0, sugarG ?: 0.0, sodiumMg ?: 0.0, satFatG ?: 0.0,
                missing = values.filterValues { it == null }.keys,
            )
        }
    }
}
