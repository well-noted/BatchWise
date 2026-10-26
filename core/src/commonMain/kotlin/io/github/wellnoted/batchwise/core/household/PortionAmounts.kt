package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * The keys and rules for [Attendee.amounts]: what someone actually had of
 * single ingredients.
 *
 * An ingredient is keyed by its position in [Recipe.ingredients], as a string
 * ("0" is the first line). Recipe lines have no ids of their own; reordering
 * a recipe's ingredients after recording an amount moves it to whatever line
 * is now at that position, and an amount whose line is gone or whose unit no
 * longer fits is ignored rather than failing the plan.
 */
object PortionAmounts {
    fun key(index: Int): String = index.toString()

    /** The ingredient position [key] names, or null if it isn't one. */
    fun index(key: String): Int? = key.toIntOrNull()?.takeIf { it >= 0 && it.toString() == key }

    /**
     * The key for an ingredient a person or agent named: its position ("2") or
     * its name. A name matches case-insensitively, exactly or as the only line
     * containing it. Null when nothing (or more than one line) matches.
     */
    fun keyFor(recipe: Recipe, ingredient: String): String? {
        val text = ingredient.trim()
        index(text)?.let { return if (it < recipe.ingredients.size) key(it) else null }
        val lower = text.lowercase()
        val exact = recipe.ingredients.indices.filter { recipe.ingredients[it].name.trim().lowercase() == lower }
        if (exact.size == 1) return key(exact[0])
        val partial = recipe.ingredients.indices.filter { lower in recipe.ingredients[it].name.lowercase() }
        return if (partial.size == 1) key(partial[0]) else null
    }

    /** True when [q] can stand for line [ing]: the line's own unit, or one its food converts to grams. */
    fun fits(ing: RecipeIngredient, food: Food?, q: Quantity): Boolean =
        q.amount >= 0 && (q.unit == ing.unit || food?.grams(q) != null)

    /**
     * Why [amounts] can't be recorded for [recipe], in a sentence for people,
     * or null when every amount fits its line.
     */
    fun problem(recipe: Recipe, catalog: FoodCatalog, amounts: Map<String, Quantity>): String? {
        for ((k, q) in amounts) {
            val i = index(k)
            val ing = i?.let(recipe.ingredients::getOrNull) ?: return "'${recipe.title}' has no ingredient $k"
            if (q.amount < 0) return "An amount can't be negative (${ing.name})"
            if (!q.amount.isFinite()) return "That amount isn't a number (${ing.name})"
            if (!fits(ing, ing.foodId?.let(catalog::food), q)) {
                val own = ing.unit?.let { " Use ${it.symbol}, or a weight." } ?: ""
                return "${ing.name} can't be measured in ${q.unit.symbol}.$own"
            }
        }
        return null
    }

    /** As [problem], but throws it. */
    fun check(recipe: Recipe, catalog: FoodCatalog, amounts: Map<String, Quantity>) {
        problem(recipe, catalog, amounts)?.let { throw IllegalArgumentException(it) }
    }
}
