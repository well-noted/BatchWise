package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.macros.MacroTarget
import kotlinx.serialization.Serializable

/** One eating occasion in a day. Occasions are arbitrary labels, not fixed meal slots. */
@Serializable
data class Occasion(val id: String, val label: String, val kcalShare: Double) {
    init {
        require(kcalShare >= 0) { "negative share" }
    }
}

/**
 * The shape of a day: how much of the person's normal intake it has
 * ([kcalMultiplier]) and how that intake is split across occasions. Shares are
 * relative and get normalised.
 */
@Serializable
data class DayTemplate(
    val id: String,
    val name: String,
    val occasions: List<Occasion>,
    val kcalMultiplier: Double = 1.0,
) {
    init {
        require(kcalMultiplier >= 0) { "negative multiplier" }
        require(occasions.map { it.id }.toSet().size == occasions.size) { "duplicate occasion ids" }
    }

    /** Splits a person's daily target across this day's occasions. */
    fun occasionTargets(daily: MacroTarget): Map<String, MacroTarget> {
        val total = occasions.sumOf { it.kcalShare }
        if (total == 0.0) return occasions.associate { it.id to daily * 0.0 }
        return occasions.associate { it.id to daily * (kcalMultiplier * it.kcalShare / total) }
    }

    fun withOccasion(o: Occasion) = copy(occasions = occasions + o)
    fun withoutOccasion(id: String) = copy(occasions = occasions.filterNot { it.id == id })

    companion object {
        private fun o(id: String, label: String, share: Double) = Occasion(id, label, share)

        val STANDARD = DayTemplate(
            "standard", "3 meals + snack",
            listOf(o("breakfast", "Breakfast", 25.0), o("lunch", "Lunch", 30.0), o("dinner", "Dinner", 30.0), o("snack1", "Snack", 15.0)),
        )
        val TWO_SNACKS = DayTemplate(
            "two_snacks", "3 meals + 2 snacks",
            listOf(
                o("breakfast", "Breakfast", 22.0), o("snack1", "Snack", 10.0), o("lunch", "Lunch", 28.0),
                o("snack2", "Snack", 10.0), o("dinner", "Dinner", 30.0),
            ),
        )
        val SIXTEEN_EIGHT = DayTemplate(
            "16_8", "16:8 (2 meals + snack)",
            listOf(o("lunch", "First meal", 45.0), o("snack1", "Snack", 10.0), o("dinner", "Second meal", 45.0)),
        )
        val OMAD = DayTemplate("omad", "One meal a day", listOf(o("meal", "Meal", 100.0)))
        val FAST = DayTemplate("fast", "Fast day", emptyList(), kcalMultiplier = 0.0)
        val FIVE_TWO_FAST = DayTemplate("fast_25", "Low day (25%)", listOf(o("meal", "Meal", 100.0)), kcalMultiplier = 0.25)
        val FEAST = DayTemplate("feast", "Feast day (×1.3)", STANDARD.occasions, kcalMultiplier = 1.3)

        val PRESETS = listOf(STANDARD, TWO_SNACKS, SIXTEEN_EIGHT, OMAD, FAST, FIVE_TWO_FAST, FEAST)
    }
}
