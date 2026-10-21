package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.units.Quantity

/** One ingredient line with its food, its weight and its nutrients for a single base serving. */
data class ResolvedLine(
    val ingredient: RecipeIngredient,
    val food: Food?,
    /** Grams in one base serving, or null when it can't be measured or converted. */
    val gramsPerServing: Double?,
    val nutrientsPerServing: Nutrients,
)

enum class ResolveIssue {
    UNMATCHED_FOOD,
    UNMEASURED,
    UNCONVERTIBLE_UNIT,

    /** Linked to a food whose calories aren't known (e.g. a household food added without a label). */
    NO_NUTRITION,
}

data class ResolveWarning(val index: Int, val ingredient: String, val issue: ResolveIssue)

/**
 * A recipe joined with the food catalog. This is the input to scaling and to
 * nutrition display.
 */
data class ResolvedRecipe(
    val recipe: Recipe,
    val lines: List<ResolvedLine>,
    val warnings: List<ResolveWarning>,
) {
    val perServing: Nutrients = Nutrients.sum(lines.map { it.nutrientsPerServing })

    /**
     * The relative gap between the computed and the source-declared kcal, or
     * null when the source declared none.
     */
    val declaredKcalDeviation: Double?
        get() = recipe.declaredNutritionPerServing?.kcal?.takeIf { it > 0 }?.let { (perServing.kcal - it) / it }

    companion object {
        fun resolve(recipe: Recipe, catalog: FoodCatalog): ResolvedRecipe {
            val warnings = mutableListOf<ResolveWarning>()
            val lines = recipe.ingredients.mapIndexed { i, ing ->
                val food = ing.foodId?.let(catalog::food)
                val grams = when {
                    food == null -> {
                        warnings += ResolveWarning(i, ing.name, ResolveIssue.UNMATCHED_FOOD); null
                    }
                    ing.quantity == null || ing.unit == null -> {
                        warnings += ResolveWarning(i, ing.name, ResolveIssue.UNMEASURED); null
                    }
                    else -> food.grams(Quantity(ing.quantity, ing.unit)).also {
                        if (it == null) warnings += ResolveWarning(i, ing.name, ResolveIssue.UNCONVERTIBLE_UNIT)
                        else if (!food.per100g.isKnown(Nutrient.KCAL)) warnings += ResolveWarning(i, ing.name, ResolveIssue.NO_NUTRITION)
                    }
                }?.let { it / recipe.servings }
                ResolvedLine(
                    ingredient = ing,
                    food = food,
                    gramsPerServing = grams,
                    nutrientsPerServing = if (food != null && grams != null) food.nutrientsFor(grams) else Nutrients.ZERO,
                )
            }
            return ResolvedRecipe(recipe, lines, warnings)
        }
    }
}
