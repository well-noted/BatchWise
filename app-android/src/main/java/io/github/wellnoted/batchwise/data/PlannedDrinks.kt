package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.DrinkIntake
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.DrinkChanges
import io.github.wellnoted.batchwise.core.recipe.Drinks as CoreDrinks

/**
 * Drinks on the plan as the phone shows and adds them. A drink recipe goes
 * on the plan as a drink card with a count per person, never as a meal sized
 * to someone's calories.
 */
object PlannedDrinks {
    /** A day's drinks, what each person had, and what one of each brings. */
    data class Day(
        val drinks: List<PlannedDrink>, val counts: List<DrinkCount>, val kcalEach: Map<String, Double>, private val intake: Map<String, DrinkIntake>,
        /** One drink's size, e.g. "330 ml", for drinks whose recipe says. */
        val sizeEach: Map<String, String> = emptyMap(),
    ) {
        fun count(drinkId: String, personId: String?): Double = counts.firstOrNull { it.drinkId == drinkId && it.personId == personId }?.count ?: 0.0

        /** What [personId] had to drink on the day, to add to what they ate. */
        fun intake(personId: String): Nutrients = intake[personId]?.nutrients ?: Nutrients.ZERO

        /**
         * What the folded drinks row says for [personId] (everyone when null): how many
         * different drinks they're down for, how many they had, and the calories those brought.
         */
        fun summary(personId: String?): Summary {
            val theirs = drinks.filter { personId == null || personId in it.people }
            val ids = theirs.map { it.id }.toSet()
            val had = counts.filter { it.drinkId in ids && (personId == null || it.personId == personId) }.sumOf { it.count }
            val kcal = if (personId != null) intake(personId).kcal else intake.values.sumOf { it.nutrients.kcal }
            return Summary(theirs.size, had, kcal)
        }

        companion object {
            val EMPTY = Day(emptyList(), emptyList(), emptyMap(), emptyMap())
        }
    }

    /** A day's drinks folded into one line: [drinks] different ones, [had] counted, [kcal] from those. */
    data class Summary(val drinks: Int, val had: Double, val kcal: Double)

    /**
     * How many different drinks [personId] has each day from [from] to [to] (everyone's when null),
     * for the Week view. Days without drinks are left out.
     */
    fun perDay(store: Store, from: IsoDate, to: IsoDate, personId: String? = null): Map<IsoDate, Int> =
        store.plannedDrinks(from, to).filter { personId == null || personId in it.people }.groupingBy { it.date }.eachCount()

    fun day(store: Store, catalog: FoodCatalog, date: IsoDate): Day {
        val drinks = store.plannedDrinks(date, date)
        if (drinks.isEmpty()) return Day.EMPTY
        // Anyone on a drink had at least one, also on drinks added before that was counted.
        val counts = DrinkCount.withDefaults(drinks, store.drinkCounts(date, date))
        val recipe = { id: String -> store.recipe(id) }
        val people = counts.map { it.personId }.distinct()
        return Day(
            drinks, counts,
            drinks.associate { d -> d.id to CoreDrinks.perDrink(d.drink, d.drink.recipeId?.let(recipe), catalog).kcal },
            people.associateWith { p -> DrinkIntake.of(p, date, drinks, counts, recipe, catalog) },
            drinks.mapNotNull { d -> d.drink.recipeId?.let(recipe)?.let(::size)?.let { d.id to it } }.toMap(),
        )
    }

    /** The occasion a drink added on its own goes on: not a meal, so the Day screen shows it after the meals. */
    const val DRINKS = PlannedDrink.ON_ITS_OWN

    /** One drink of [recipe]: one serving of its main ingredient, e.g. "330 ml". Null when the recipe doesn't say. */
    fun size(recipe: Recipe): String? {
        val main = recipe.ingredients.filter { !it.optional && it.quantity != null }.maxByOrNull { it.quantity ?: 0.0 } ?: return null
        val each = (main.quantity ?: return null) / recipe.servings.coerceAtLeast(1.0)
        val unit = main.unit?.takeIf { it.name != "ITEM" }?.name?.lowercase()
        return AmountFormat.number(each, false) + (unit?.let { " $it" } ?: " ${main.name.lowercase()}")
    }

    /** [recipe] as a drink: its title, linked to it, and marked alcoholic when its ingredients or name say so. */
    fun pairing(recipe: Recipe, catalog: FoodCatalog): DrinkPairing {
        val plain = DrinkPairing(recipe.title, recipeId = recipe.id)
        return if (CoreDrinks.hasAlcohol(plain, recipe, catalog)) plain.copy(alcoholic = true) else plain
    }

    /**
     * Puts drink [recipe] on the plan for each day, occasion and people in [entries]
     * (what the add-to-plan dialog chose), as one undoable batch. [replacing] is a
     * meal entry it was planned as before, taken off. Each person it's for has one
     * more of it, so adding the same drink to the same day again adds one to the
     * count. Anyone who avoids alcohol is left off a drink with alcohol; when that
     * leaves nobody, it's refused.
     */
    fun plan(store: Store, catalog: FoodCatalog, recipe: Recipe, entries: List<PlanEntry>, replacing: String? = null): Long? {
        if (entries.isEmpty()) return null
        val drink = pairing(recipe, catalog)
        val household = store.household()
        val planned = entries.map { e ->
            val people = e.attendees.map { it.personId }.filter { id -> !drink.alcoholic || household?.person(id)?.avoidsAlcohol != true }
            require(people.isNotEmpty()) { "${recipe.title} has alcohol, and everyone it's for avoids alcohol" }
            PlannedDrink(PlannedDrink.idFor(e.date, e.occasionId, drink.name), e.date, e.occasionId, drink, people)
        }
        val label = if (planned.size == 1) "${planned[0].date} ${planned[0].occasionId}" else "${planned.size} days"
        val adds = planned.distinctBy { it.id }.flatMap { d ->
            DrinkChanges.add(d, store.plannedDrinks(d.date, d.date).firstOrNull { it.id == d.id }, store.drinkCounts(d.date, d.date))
        }
        return store.commit("Add ${recipe.title} to $label", listOfNotNull(replacing?.let(Change::DeletePlanEntry)) + adds)
    }
}
