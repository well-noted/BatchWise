package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role

/**
 * Drink pairings, off unless someone turns them on, and alcohol only when
 * this phone also allows it. Both are per phone, so someone who doesn't
 * drink just leaves them off; a person whose restrictions rule out alcohol
 * never gets it on their phone, whatever the setting says.
 */
object Drinks {
    private const val META_ON = "drink_pairings"
    private const val META_ALCOHOL = "drink_alcohol"

    fun on(store: Store): Boolean = store.meta(META_ON) == "1"

    fun setOn(store: Store, on: Boolean) = store.setMeta(META_ON, if (on) "1" else "")

    /** The setting itself, as shown. [alcohol] is what applies. */
    fun alcoholSetting(store: Store): Boolean = store.meta(META_ALCOHOL) == "1"

    fun setAlcohol(store: Store, on: Boolean) = store.setMeta(META_ALCOHOL, if (on) "1" else "")

    /** Whether this phone's person avoids alcohol (a restriction that rules it out). */
    fun personAvoidsAlcohol(store: Store): Boolean {
        val h = store.household() ?: return false
        val me = ThisPhone.personId(store, h)?.let(h::person) ?: return false
        val drink = Food("alcohol-check", "alcohol", Nutrients.of(null, null, null, null), traits = setOf(FoodTrait.ALCOHOL))
        return me.restrictions.any { !it.rule.allows(drink) }
    }

    /** Alcohol is suggested only with pairings on, the setting on, and nothing ruling it out. */
    fun alcohol(store: Store): Boolean = on(store) && alcoholSetting(store) && !personAvoidsAlcohol(store)

    /**
     * The question for a pairing: drinks that suit the meal (coffee or juice
     * with breakfast, wine or beer with dinner when alcohol is allowed),
     * always with a non-alcoholic one, and none at all with alcohol when it
     * isn't allowed.
     */
    fun question(r: Recipe, category: MealCategory, alcohol: Boolean): String {
        val main = r.ingredients.filter { it.role != Role.FIXED && it.role != Role.FLAVOR }.ifEmpty { r.ingredients }.take(6).joinToString { it.name.lowercase() }
        val meal = when (category) {
            MealCategory.BREAKFAST -> "breakfast"
            MealCategory.SNACK -> "a snack"
            MealCategory.MAIN -> "lunch or dinner"
        }
        val kinds = if (alcohol) "Any drink that suits it: coffee, tea, juice, a mocktail, or wine, beer or a cocktail where they fit the meal."
        else "Non-alcoholic drinks only: coffee, tea, juice, sparkling drinks, mocktails. No alcohol at all."
        return "Suggest a drink to have with ${r.title}" + (if (main.isNotEmpty()) " ($main)" else "") + ", eaten as $meal. $kinds " +
            "Give two or three, each as a short name and one line on why it works" + (if (alcohol) ", with at least one non-alcoholic." else ".")
    }
}
