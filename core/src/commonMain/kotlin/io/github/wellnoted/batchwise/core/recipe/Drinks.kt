package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.people.Person
import kotlinx.serialization.Serializable

/**
 * A drink that goes with a recipe, saved on it so it shows without asking
 * again: "Pairs with a dry riesling". [recipeId] points at a drink recipe
 * (see [MealCategory.DRINK]) when there is one, so it can be made from what's
 * at home. [alcoholic] lets a phone with alcohol switched off hide it.
 */
@Serializable
data class DrinkPairing(
    val name: String,
    val note: String? = null,
    val alcoholic: Boolean = false,
    val recipeId: String? = null,
) {
    init {
        require(name.isNotBlank()) { "a pairing needs a name" }
    }
}

object Drinks {
    /** True when any linked ingredient's food has [FoodTrait.ALCOHOL]. Unlinked lines don't count. */
    fun isAlcoholic(recipe: Recipe, catalog: FoodCatalog): Boolean =
        recipe.ingredients.any { ing -> ing.foodId?.let { catalog.food(it) }?.traits?.contains(FoodTrait.ALCOHOL) == true }

    /** Whether [pairing] can be offered to everyone in [people]: not when it's alcoholic and someone avoids alcohol. */
    fun suits(pairing: DrinkPairing, people: Collection<Person>): Boolean = !pairing.alcoholic || people.none { it.avoidsAlcohol }

    /**
     * [existing] with [added] put on the end, skipping names already there
     * (ignoring case and spaces at the ends), so asking twice doesn't list a
     * drink twice. The first of a repeated name wins.
     */
    fun merge(existing: List<DrinkPairing>, added: List<DrinkPairing>): List<DrinkPairing> {
        val seen = mutableSetOf<String>()
        return (existing + added).filter { seen.add(key(it.name)) }
    }

    /** [pairings] without repeated names, as a replacement list is stored. */
    fun distinct(pairings: List<DrinkPairing>): List<DrinkPairing> = merge(emptyList(), pairings)

    private fun key(name: String) = name.trim().lowercase()
}
