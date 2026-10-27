package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A drink recipe goes on the plan as a drink card that each person counts, never as a meal sized to their calories. */
class PlanDrinkRecipeTest {
    private val day = "2026-10-21"
    private val lager = Food("user:lager", "Pale lager", Nutrients(kcal = 42.0), traits = setOf(FoodTrait.ALCOHOL))
    private val can = Recipe("lager-can", "Pale Lager Can", 1.0, listOf(RecipeIngredient("Pale lager", foodId = lager.id, quantity = 350.0, unit = MeasureUnit.G)))
    private val noAlcohol = DietRule("no_alcohol", "No alcohol", setOf(FoodTrait.ALCOHOL))

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        store.commit(
            "Setup",
            listOf(
                Change.UpsertPerson(Person("pip", "Pip", kcalOverride = 2000.0)),
                Change.UpsertPerson(Person("rowan", "Rowan", kcalOverride = 2400.0, restrictions = listOf(Restriction(noAlcohol, Severity.PREFERENCE)))),
                Change.UpsertFood(lager), Change.UpsertRecipe(can),
            ),
        )
        return store to AppCatalog(store, testFoods())
    }

    @Test
    fun aDrinkRecipeBecomesADrinkCardNotAMeal() {
        val (store, catalog) = setUp()
        val entries = listOf(day, "2026-10-22").map { Planning.entry(it, "dinner", can.id, listOf(Attendee("pip"), Attendee("rowan"))) }
        val id = PlannedDrinks.plan(store, catalog, can, entries)!!
        assertTrue(store.planEntries(day, "2026-10-22").isEmpty(), "no meal is planned")
        val drinks = store.plannedDrinks(day, "2026-10-22")
        assertEquals(2, drinks.size)
        val first = drinks.first()
        assertEquals(can.id, first.drink.recipeId)
        assertTrue(first.drink.alcoholic)
        assertEquals(listOf("pip"), first.people, "someone who avoids alcohol is left off")

        store.undo(id)
        assertTrue(store.plannedDrinks(day, "2026-10-22").isEmpty())
    }

    @Test
    fun aDrinkPlannedAsAMealBeforeIsMovedToADrinkCard() {
        val (store, catalog) = setUp()
        val meal = Planning.entry(day, "dinner", can.id, listOf(Attendee("pip")))
        Planning.save(store, meal, can.title)
        PlannedDrinks.plan(store, catalog, can, listOf(meal), replacing = meal.id)
        assertTrue(store.planEntries(day, day).isEmpty())
        assertEquals(1, store.plannedDrinks(day, day).size)
    }

    @Test
    fun nobodyLeftWhoMayHaveItIsRefused() {
        val (store, catalog) = setUp()
        assertFailsWith<IllegalArgumentException> { PlannedDrinks.plan(store, catalog, can, listOf(Planning.entry(day, "dinner", can.id, listOf(Attendee("rowan"))))) }
        assertTrue(store.plannedDrinks(day, day).isEmpty())
    }

    @Test
    fun theDayCountsWhatEachPersonHad() {
        val (store, catalog) = setUp()
        PlannedDrinks.plan(store, catalog, can, listOf(Planning.entry(day, "dinner", can.id, listOf(Attendee("pip")))))
        val drink = store.plannedDrinks(day, day).single()
        assertEquals(147.0, PlannedDrinks.day(store, catalog, day).kcalEach.getValue(drink.id), 1.0)

        store.setDrinkCount(drink, "pip", 2.0)
        val d = PlannedDrinks.day(store, catalog, day)
        assertEquals(2.0, d.count(drink.id, "pip"))
        assertEquals(294.0, d.intake("pip").kcal, 2.0)
        assertEquals(0.0, d.intake("rowan").kcal)
    }

    @Test
    fun theFoldedRowCountsEachPersonsDrinksAndTheirCalories() {
        val (store, catalog) = setUp()
        val lemon = Food("user:lemonade", "Lemonade", Nutrients(kcal = 40.0))
        val lemonade = Recipe("lemonade", "Lemonade", 1.0, listOf(RecipeIngredient("Lemonade", foodId = lemon.id, quantity = 250.0, unit = MeasureUnit.G)))
        store.commit("Lemonade", listOf(Change.UpsertFood(lemon), Change.UpsertRecipe(lemonade)))
        val both = listOf(Attendee("pip"), Attendee("rowan"))
        PlannedDrinks.plan(store, catalog, can, listOf(day, "2026-10-22").map { Planning.entry(it, "dinner", can.id, listOf(Attendee("pip"))) })
        PlannedDrinks.plan(store, catalog, lemonade, listOf(Planning.entry(day, PlannedDrinks.DRINKS, lemonade.id, both)))
        val drinks = store.plannedDrinks(day, day)
        val lager = drinks.first { it.drink.recipeId == can.id }
        val lemon1 = drinks.first { it.drink.recipeId == lemonade.id }

        // Added is had: one of each so far.
        assertEquals(PlannedDrinks.Summary(2, 2.0, 247.0), PlannedDrinks.day(store, catalog, day).summary("pip").let { it.copy(kcal = Math.round(it.kcal).toDouble()) })

        store.setDrinkCount(lager, "pip", 2.0)
        store.setDrinkCount(lemon1, "pip", 1.0)
        store.setDrinkCount(lemon1, "rowan", 1.0)
        val d = PlannedDrinks.day(store, catalog, day)
        val pip = d.summary("pip")
        assertEquals(2, pip.drinks)
        assertEquals(3.0, pip.had)
        assertEquals(394.0, pip.kcal, 2.0)
        // The folded line and the day's totals use the same calories.
        assertEquals(d.intake("pip").kcal, pip.kcal)
        val rowan = d.summary("rowan")
        assertEquals(1, rowan.drinks, "the lager isn't Rowan's")
        assertEquals(1.0, rowan.had)
        assertEquals(100.0, rowan.kcal, 1.0)
        val everyone = d.summary(null)
        assertEquals(2, everyone.drinks)
        assertEquals(4.0, everyone.had)
        assertEquals(pip.kcal + rowan.kcal, everyone.kcal, 0.01)

        assertEquals(PlannedDrinks.Summary(0, 0.0, 0.0), PlannedDrinks.day(store, catalog, "2026-10-23").summary("pip"))
    }

    @Test
    fun addingADrinkIsHavingOneAndCountingDownToNoneTakesItOff() {
        val (store, catalog) = setUp()
        val lemon = Recipe("lemonade", "Lemonade", 1.0, listOf(RecipeIngredient("Lemonade", quantity = 250.0, unit = MeasureUnit.ML)))
        store.commit("Lemonade", listOf(Change.UpsertRecipe(lemon)))
        val add = { people: List<String> -> PlannedDrinks.plan(store, catalog, lemon, listOf(Planning.entry(day, PlannedDrinks.DRINKS, lemon.id, people.map(::Attendee)))) }
        add(listOf("pip"))
        val drink = store.plannedDrinks(day, day).single()
        assertEquals(1.0, PlannedDrinks.day(store, catalog, day).count(drink.id, "pip"))

        // The same drink again is one more on the same card; someone new joins it with one.
        add(listOf("pip", "rowan"))
        val d = PlannedDrinks.day(store, catalog, day)
        assertEquals(1, d.drinks.size)
        assertEquals(listOf("pip", "rowan"), d.drinks.single().people)
        assertEquals(2.0, d.count(drink.id, "pip"))
        assertEquals(1.0, d.count(drink.id, "rowan"))

        // None takes Rowan off; then none for Pip takes the card off, and undo brings it back.
        store.setDrinkCount(d.drinks.single(), "rowan", 0.0)
        assertEquals(listOf("pip"), store.plannedDrinks(day, day).single().people)
        val gone = store.setDrinkCount(store.plannedDrinks(day, day).single(), "pip", 0.0)!!
        assertTrue(store.plannedDrinks(day, day).isEmpty())
        store.undo(gone)
        assertEquals(2.0, PlannedDrinks.day(store, catalog, day).count(drink.id, "pip"))
    }

    @Test
    fun aDrinkAddedBeforeAddingCountedReadsAsOne() {
        val (store, catalog) = setUp()
        val old = io.github.wellnoted.batchwise.core.household.PlannedDrink(
            "old", day, PlannedDrinks.DRINKS, io.github.wellnoted.batchwise.core.recipe.DrinkPairing("Old tea", kcal = 10.0), listOf("pip", "rowan"),
        )
        store.commit("Old drink", listOf(Change.UpsertPlannedDrink(old)))
        assertTrue(store.drinkCounts(day, day).isEmpty(), "nothing rewritten")
        val d = PlannedDrinks.day(store, catalog, day)
        assertEquals(1.0, d.count("old", "pip"))
        assertEquals(PlannedDrinks.Summary(1, 1.0, 10.0), d.summary("rowan"))
        assertEquals(10.0, d.intake("pip").kcal, "and it's in the day's totals")
    }

    @Test
    fun theWeekShowsHowManyDrinksEachDayHasAndNothingForDaysWithout() {
        val (store, catalog) = setUp()
        val cider = Recipe("cider", "Pear Cider", 2.0, listOf(RecipeIngredient("Pear cider", quantity = 660.0, unit = MeasureUnit.ML)))
        store.commit("Cider", listOf(Change.UpsertRecipe(cider)))
        val pip = listOf(Attendee("pip"))
        PlannedDrinks.plan(store, catalog, can, listOf(day, "2026-10-24").map { Planning.entry(it, "dinner", can.id, pip) })
        PlannedDrinks.plan(store, catalog, cider, listOf(Planning.entry(day, PlannedDrinks.DRINKS, cider.id, pip)))
        // The same drink again is still one drink on the day.
        PlannedDrinks.plan(store, catalog, cider, listOf(Planning.entry(day, PlannedDrinks.DRINKS, cider.id, pip)))
        assertEquals(mapOf(day to 2, "2026-10-24" to 1), PlannedDrinks.perDay(store, "2026-10-19", "2026-10-25"))
        assertTrue(PlannedDrinks.perDay(store, "2026-10-26", "2026-11-01").isEmpty())

        // Drinks are each person's own: the week counts only theirs.
        val lemon = Recipe("lemonade", "Lemonade", 1.0, listOf(RecipeIngredient("Lemonade", quantity = 250.0, unit = MeasureUnit.ML)))
        store.commit("Lemonade", listOf(Change.UpsertRecipe(lemon)))
        PlannedDrinks.plan(store, catalog, lemon, listOf(Planning.entry("2026-10-23", PlannedDrinks.DRINKS, lemon.id, listOf(Attendee("rowan")))))
        assertEquals(mapOf(day to 2, "2026-10-24" to 1), PlannedDrinks.perDay(store, "2026-10-19", "2026-10-25", "pip"))
        assertEquals(mapOf("2026-10-23" to 1), PlannedDrinks.perDay(store, "2026-10-19", "2026-10-25", "rowan"))
    }

    @Test
    fun differentDrinksOnADayEachGetACardAndOneDrinkIsAServing() {
        val (store, catalog) = setUp()
        val cider = Recipe("cider", "Pear Cider", 2.0, listOf(RecipeIngredient("Pear cider", quantity = 660.0, unit = MeasureUnit.ML)))
        store.commit("Cider", listOf(Change.UpsertRecipe(cider)))
        val pip = listOf(Attendee("pip"))
        // Added on their own, not with a meal.
        PlannedDrinks.plan(store, catalog, can, listOf(Planning.entry(day, PlannedDrinks.DRINKS, can.id, pip)))
        PlannedDrinks.plan(store, catalog, cider, listOf(Planning.entry(day, PlannedDrinks.DRINKS, cider.id, pip)))
        PlannedDrinks.plan(store, catalog, can, listOf(Planning.entry(day, PlannedDrinks.DRINKS, can.id, pip)))
        val drinks = store.plannedDrinks(day, day)
        assertEquals(setOf("Pale Lager Can", "Pear Cider"), drinks.map { it.drink.name }.toSet(), "two drinks, two cards; the same one twice is one card to count")
        assertTrue(drinks.all { it.occasionId == PlannedDrinks.DRINKS })

        val d = PlannedDrinks.day(store, catalog, day)
        assertEquals("330 ml", d.sizeEach[drinks.first { it.drink.recipeId == "cider" }.id], "one drink is one serving")
        assertEquals("350 g", PlannedDrinks.size(can))
    }
}
