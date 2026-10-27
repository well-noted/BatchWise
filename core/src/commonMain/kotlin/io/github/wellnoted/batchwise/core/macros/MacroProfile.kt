package io.github.wellnoted.batchwise.core.macros

import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** An energy and macro target, either for a day or for a single eating occasion. */
@Serializable
data class MacroTarget(val kcal: Double, val proteinG: Double, val carbsG: Double, val fatG: Double) {
    operator fun times(k: Double) = MacroTarget(kcal * k, proteinG * k, carbsG * k, fatG * k)

    companion object {
        fun of(n: Nutrients) = MacroTarget(n.kcal, n.proteinG, n.carbsTotalG, n.fatG)
    }
}

@Serializable
sealed interface MacroSplit {
    /** Energy percentages. Each must be ≥ 0 and the three must sum to 100. */
    @Serializable
    @SerialName("percent")
    data class Percent(val protein: Double, val carbs: Double, val fat: Double) : MacroSplit {
        init {
            require(protein >= 0 && carbs >= 0 && fat >= 0) { "negative percentage" }
            require(kotlin.math.abs(protein + carbs + fat - 100.0) < 0.5) { "percentages must sum to 100" }
        }
    }

    /**
     * Fixed daily grams. Energy comes from the macros, so it ignores the
     * person's kcal estimate.
     */
    @Serializable
    @SerialName("grams")
    data class Grams(val proteinG: Double, val carbsG: Double, val fatG: Double) : MacroSplit

    /**
     * Protein in g per kg of bodyweight and fat as an energy percentage. Carbs
     * fill the remaining energy.
     */
    @Serializable
    @SerialName("protein_per_kg")
    data class ProteinPerKg(val proteinGPerKg: Double, val fatPercent: Double) : MacroSplit
}

@Serializable
data class MacroProfile(val id: String, val name: String, val split: MacroSplit) {

    fun target(dailyKcal: Double, bodyWeightKg: Double? = null): MacroTarget = when (val s = split) {
        is MacroSplit.Percent -> MacroTarget(
            kcal = dailyKcal,
            proteinG = dailyKcal * s.protein / 100 / 4,
            carbsG = dailyKcal * s.carbs / 100 / 4,
            fatG = dailyKcal * s.fat / 100 / 9,
        )
        is MacroSplit.Grams -> MacroTarget(s.proteinG * 4 + s.carbsG * 4 + s.fatG * 9, s.proteinG, s.carbsG, s.fatG)
        is MacroSplit.ProteinPerKg -> {
            val weight = requireNotNull(bodyWeightKg) { "${s::class.simpleName} needs bodyweight" }
            val protein = s.proteinGPerKg * weight
            val fat = dailyKcal * s.fatPercent / 100 / 9
            val carbs = ((dailyKcal - protein * 4 - fat * 9) / 4).coerceAtLeast(0.0)
            MacroTarget(dailyKcal, protein, carbs, fat)
        }
    }

    companion object {
        val BALANCED = percent("balanced", "Balanced", 30, 40, 30)
        val HIGH_PROTEIN = percent("high_protein", "High protein", 40, 30, 30)
        val LOWER_CARB = percent("lower_carb", "Lower carb", 35, 25, 40)
        val KETO = percent("keto", "Keto", 25, 5, 70)
        val ENDURANCE = percent("endurance", "Endurance", 20, 55, 25)

        val PRESETS = listOf(BALANCED, HIGH_PROTEIN, LOWER_CARB, KETO, ENDURANCE)

        fun percent(id: String, name: String, p: Int, c: Int, f: Int) =
            MacroProfile(id, name, MacroSplit.Percent(p.toDouble(), c.toDouble(), f.toDouble()))

        private val CODE = Regex("""^p(\d{1,2})-c(\d{1,2})-f(\d{1,2})$""")

        /** Parses compact split codes such as `p40-c30-f30` (the variant names in another app's export). */
        fun parseCode(code: String): MacroProfile? {
            val m = CODE.matchEntire(code.trim().lowercase()) ?: return null
            val (p, c, f) = m.destructured
            if (p.toInt() + c.toInt() + f.toInt() != 100) return null
            return percent(code, "P$p / C$c / F$f", p.toInt(), c.toInt(), f.toInt())
        }

        fun codeOf(p: Double, c: Double, f: Double) = "p${p.roundToInt()}-c${c.roundToInt()}-f${f.roundToInt()}"
    }
}
