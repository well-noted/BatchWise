package io.github.wellnoted.batchwise.core.food

import io.github.wellnoted.batchwise.core.food.FoodTrait.*
import kotlinx.serialization.Serializable

/** A diet or allergen, defined as the food traits it rules out. */
@Serializable
data class DietRule(val id: String, val name: String, val forbidden: Set<FoodTrait>) {
    fun allows(food: Food): Boolean = food.traits.none { it in forbidden }

    companion object {
        val VEGETARIAN = DietRule("vegetarian", "Vegetarian", setOf(RED_MEAT, PORK, POULTRY, FISH, SHELLFISH, OTHER_ANIMAL))
        val VEGAN = DietRule("vegan", "Vegan", VEGETARIAN.forbidden + setOf(DAIRY, EGG, HONEY))
        val PESCATARIAN = DietRule("pescatarian", "Pescatarian", setOf(RED_MEAT, PORK, POULTRY, OTHER_ANIMAL))
        val DAIRY_FREE = DietRule("dairy_free", "Dairy-free", setOf(DAIRY))
        val GLUTEN_FREE = DietRule("gluten_free", "Gluten-free", setOf(GLUTEN))
        val NO_PORK = DietRule("no_pork", "No pork", setOf(PORK))
        val HALAL = DietRule("halal", "Halal (ingredients)", setOf(PORK, ALCOHOL, OTHER_ANIMAL))
        val NO_ALCOHOL = DietRule("no_alcohol", "No alcohol", setOf(ALCOHOL))

        // The US "top 9" allergens.
        val ALLERGEN_MILK = DietRule("allergen_milk", "Milk", setOf(DAIRY))
        val ALLERGEN_EGG = DietRule("allergen_egg", "Egg", setOf(EGG))
        val ALLERGEN_FISH = DietRule("allergen_fish", "Fish", setOf(FISH))
        val ALLERGEN_SHELLFISH = DietRule("allergen_shellfish", "Shellfish", setOf(SHELLFISH))
        val ALLERGEN_TREE_NUT = DietRule("allergen_tree_nut", "Tree nuts", setOf(TREE_NUT))
        val ALLERGEN_PEANUT = DietRule("allergen_peanut", "Peanuts", setOf(PEANUT))
        val ALLERGEN_WHEAT = DietRule("allergen_wheat", "Wheat", setOf(WHEAT))
        val ALLERGEN_SOY = DietRule("allergen_soy", "Soy", setOf(SOY))
        val ALLERGEN_SESAME = DietRule("allergen_sesame", "Sesame", setOf(SESAME))

        val PRESETS = listOf(
            VEGETARIAN, VEGAN, PESCATARIAN, DAIRY_FREE, GLUTEN_FREE, NO_PORK, HALAL, NO_ALCOHOL,
            ALLERGEN_MILK, ALLERGEN_EGG, ALLERGEN_FISH, ALLERGEN_SHELLFISH, ALLERGEN_TREE_NUT,
            ALLERGEN_PEANUT, ALLERGEN_WHEAT, ALLERGEN_SOY, ALLERGEN_SESAME,
        )
    }
}

@Serializable
enum class Severity {
    /** Must never be served. Forces a substitution for the whole shared batch. */
    ALLERGY,

    /** A preference. The user chooses between substituting the batch and splitting it. */
    PREFERENCE,
}

@Serializable
data class Restriction(val rule: DietRule, val severity: Severity)

/** What to do when people sharing one batch have different restrictions. */
@Serializable
enum class MixedBatchPolicy { SUBSTITUTE_WHOLE_BATCH, SPLIT_PORTION, ASK }

@Serializable
data class MixedBatchSettings(
    val allergy: MixedBatchPolicy = MixedBatchPolicy.SUBSTITUTE_WHOLE_BATCH,
    val preference: MixedBatchPolicy = MixedBatchPolicy.ASK,
) {
    fun policyFor(severity: Severity) = when (severity) {
        Severity.ALLERGY -> allergy
        Severity.PREFERENCE -> preference
    }
}
