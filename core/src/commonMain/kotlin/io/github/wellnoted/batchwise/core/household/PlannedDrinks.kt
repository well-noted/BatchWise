package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.Recipe
import kotlinx.serialization.Serializable

/**
 * A drink on a day's plan, shown as its own card next to the meals: a
 * pairing added from the meal it goes with ([entryId]), or any drink added to
 * the day, a drink recipe or not. A drink added to the day on its own, not
 * with a meal, is at occasion [ON_ITS_OWN]. Each person records how many they had
 * ([DrinkCount]); the drink itself holds no counts, so editing it never
 * touches what anyone had. Being on a drink is having at least one: adding it
 * counts 1, and counting down to none takes the person off it (see
 * [io.github.wellnoted.batchwise.core.state.DrinkChanges]).
 *
 * [people] are who it's for, and who the card shows to. Nobody who avoids
 * alcohol is ever among them for a drink with alcohol: applying a change
 * leaves them out (see [forPeople]).
 */
@Serializable
data class PlannedDrink(
    val id: String,
    val date: IsoDate,
    /** The occasion it's had at: its meal's, or [ON_ITS_OWN] for a drink that isn't with a meal. */
    val occasionId: String,
    val drink: DrinkPairing,
    val people: List<String>,
    /** The plan entry of the meal it goes with, when it was added from one. */
    val entryId: String? = null,
) {
    init {
        requireIsoDate(date)
    }

    /** Whether it's a drink on its own, not with a meal (see [ON_ITS_OWN]). */
    val onItsOwn: Boolean get() = entryId == null && occasionId == ON_ITS_OWN

    /**
     * This drink as it's stored: marked alcoholic when it [seems so][DrinkPairing.seemsAlcoholic],
     * and then without anyone in [household] who avoids alcohol.
     */
    fun forPeople(household: Household): PlannedDrink {
        if (!drink.seemsAlcoholic) return this
        return copy(drink = drink.copy(alcoholic = true), people = people.filter { id -> household.person(id)?.avoidsAlcohol != true })
    }

    companion object {
        /**
         * The occasion of a drink that isn't with a meal: one added to the day
         * on its own, shown as its own card after the meals. It's no meal in
         * any day template, and nothing should treat it as one.
         */
        const val ON_ITS_OWN = "drinks"

        /** What [ON_ITS_OWN] is called wherever an occasion's name is shown. */
        const val ON_ITS_OWN_LABEL = "On its own"

        /** Same meal, same drink: the same id, so adding it twice doesn't make two cards. */
        fun idFor(date: IsoDate, occasionId: String, name: String) =
            "$date:$occasionId:drink:" + name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    }
}

/** How many of drink [drinkId] [personId] had. One record per person, so each phone shows and changes only its own. */
@Serializable
data class DrinkCount(val drinkId: String, val personId: String, val count: Double) {
    init {
        require(count > 0 && count.isFinite() && count <= 100) { "a drink count is more than 0 and at most 100" }
    }

    val key: String get() = "$drinkId:$personId"

    companion object {
        /**
         * [counts] with anyone on one of [drinks] who has no count as having 1:
         * being on a drink is having one. Drinks added before adding counted 1
         * read this way, so nothing needs rewriting.
         */
        fun withDefaults(drinks: List<PlannedDrink>, counts: List<DrinkCount>): List<DrinkCount> {
            val have = counts.map { it.key }.toSet()
            return counts + drinks.flatMap { d -> d.people.map { DrinkCount(d.id, it, 1.0) } }.filter { it.key !in have }.distinctBy { it.key }
        }
    }
}

/** What a person had to drink on a day: how many drinks, their nutrition, and grams of alcohol. */
data class DrinkIntake(val drinks: Double, val nutrients: Nutrients, val alcoholG: Double) {
    /** [alcoholG] in US standard drinks. */
    val standardDrinks: Double get() = alcoholG / DrinkPairing.STANDARD_DRINK_G

    companion object {
        val NONE = DrinkIntake(0.0, Nutrients.ZERO, 0.0)

        /**
         * [personId]'s drinks on [date], from [drinks] and their [counts].
         * A drink with no alcohol estimate counts no alcohol.
         */
        fun of(
            personId: String,
            date: IsoDate,
            drinks: List<PlannedDrink>,
            counts: List<DrinkCount>,
            recipes: (String) -> Recipe?,
            catalog: FoodCatalog,
        ): DrinkIntake {
            val byId = drinks.filter { it.date == date }.associateBy { it.id }
            return DrinkCount.withDefaults(byId.values.toList(), counts).filter { it.personId == personId && it.drinkId in byId }.fold(NONE) { acc, c ->
                val d = byId.getValue(c.drinkId).drink
                val per = Drinks.perDrink(d, d.recipeId?.let(recipes), catalog)
                DrinkIntake(acc.drinks + c.count, acc.nutrients + per * c.count, acc.alcoholG + (d.alcoholG ?: 0.0) * c.count)
            }
        }
    }
}

/** Whether [person] may be counted for [drink]: anyone, unless it has alcohol and they avoid it. */
fun Person.mayHave(drink: DrinkPairing): Boolean = !drink.seemsAlcoholic || !avoidsAlcohol
