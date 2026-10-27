package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.ui.Measures
import io.github.wellnoted.batchwise.ui.WeightUnits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewsTest {
    private val foods = testFoods()

    @Test
    fun measuresShowWeightThenKitchenMeasure() {
        val rice = foods.food("usda:2")!! // 158 g per cup
        assertEquals("316 g (2 cups)", Measures.format(Quantity(316.0, MeasureUnit.G), rice, WeightUnits.GRAMS))
        assertEquals("11.1 oz (2 cups)", Measures.format(Quantity(316.0, MeasureUnit.G), rice, WeightUnits.OUNCES))
        assertEquals("1.0 lb", Measures.weight(453.6, WeightUnits.OUNCES))
        val banana = foods.food("usda:7")!! // 118 g each
        assertEquals("236 g (2)", Measures.format(Quantity(236.0, MeasureUnit.G), banana, WeightUnits.GRAMS))
        val oil = foods.food("usda:3")!!
        assertEquals("1 tbsp (13.5 g)", Measures.format(Quantity(1.0, MeasureUnit.TBSP), oil, WeightUnits.GRAMS))
        assertEquals("100 g", Measures.format(Quantity(100.0, MeasureUnit.G), null, WeightUnits.GRAMS))
    }

    @Test
    fun mealKindsAreGuessedFromTitles() {
        assertEquals(MealCategory.BREAKFAST, MealCategory.guess("Blueberry Overnight Oats"))
        assertEquals(MealCategory.SNACK, MealCategory.guess("Peanut Butter Energy Bites"))
        assertEquals(MealCategory.MAIN, MealCategory.guess("Chicken Cacciatore"))
        assertNull(MealCategory.tagged(emptySet()))
        // A tag set by a person or an agent wins over the title guess.
        assertEquals(MealCategory.SNACK, MealCategory.of(setOf("meal:snack"), "Protein Pancakes"))
        assertEquals(MealCategory.MAIN, MealCategory.parse("Lunch/Dinner"))
        assertFalse(MealCategory.MAIN.occasions.contains("breakfast"))
        assertTrue("lunch" in MealCategory.MAIN.occasions && "dinner" in MealCategory.MAIN.occasions)
    }

    @Test
    fun weekMarksCookAndLeftoverDaysAndCountsEaten() {
        val store = memoryStore()
        val catalog = AppCatalog(store, foods)
        store.commit("People", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))))
        val bowl = Recipe(
            "r1", "Bowl", 2.0,
            listOf(
                RecipeIngredient("Chicken", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
                RecipeIngredient("Rice", "usda:2", 500.0, MeasureUnit.G, role = Role.CARB),
            ),
        )
        store.commit("Recipe", listOf(Change.UpsertRecipe(bowl)))
        val people = listOf(Attendee("thomas"), Attendee("ande"))
        Planning.saveAll(store, listOf("2026-10-19", "2026-10-20").map { Planning.entry(it, "lunch", "r1", people) }, "Bowl")

        val view = PlanView.build(store, catalog, "2026-10-19", "2026-10-25")
        assertEquals(listOf(true, false), view.entries.sortedBy { it.entry.date }.map { it.cookDay })
        // Made fresh: cooked on each day it's eaten, and undo puts it back.
        val fresh = store.commit("Fresh", listOf(Change.SetRecipePrep("r1", io.github.wellnoted.batchwise.core.recipe.PrepStyle.FRESH)))
        assertEquals(listOf(true, true), PlanView.build(store, catalog, "2026-10-19", "2026-10-25").entries.sortedBy { it.entry.date }.map { it.cookDay })
        store.undo(fresh!!)
        assertEquals(listOf(true, false), PlanView.build(store, catalog, "2026-10-19", "2026-10-25").entries.sortedBy { it.entry.date }.map { it.cookDay })
        val monday = view.on("2026-10-19").single()
        assertEquals(660.0, monday.portions.getValue("thomas")!!.kcal, 660 * 0.06)
        assertEquals(360.0, monday.portions.getValue("ande")!!.kcal, 360 * 0.06)
        assertEquals(0.0, view.eatenOn("thomas", "2026-10-19").kcal)

        val ate = store.setEaten(monday.entry, "thomas", true)
        // Eaten without being cooked through the app: it was made that day, so it's marked cooked; Tuesday isn't.
        assertEquals("2026-10-19", store.planEntry(monday.entry.id)!!.cookedOn)
        assertNull(store.planEntries("2026-10-20", "2026-10-20").single().cookedOn)
        store.undo(ate!!)
        assertNull(store.planEntry(monday.entry.id)!!.cookedOn)
        store.setEaten(monday.entry, "thomas", true)
        val after = PlanView.build(store, catalog, "2026-10-19", "2026-10-25")
        assertEquals(after.on("2026-10-19").single().portions.getValue("thomas")!!.kcal, after.eatenOn("thomas", "2026-10-19").kcal)
        assertEquals(0.0, after.eatenOn("ande", "2026-10-19").kcal)
        assertEquals(2200.0, after.dayTarget("thomas", "2026-10-19")!!.kcal)
        assertEquals("🐵", after.avatar("thomas"))
    }

    @Test
    fun loggedOutsideMealsCountAsEaten() {
        val store = memoryStore()
        val catalog = AppCatalog(store, foods)
        store.commit("People", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0))))
        val today = java.time.LocalDate.now().toString()
        val meal = io.github.wellnoted.batchwise.core.household.PlanEntry(
            "$today:lunch:thomas", today, "lunch",
            io.github.wellnoted.batchwise.core.household.MealSource.External(
                "Homemade lentil bowl (from a photo)",
                io.github.wellnoted.batchwise.core.nutrition.Nutrients(kcal = 540.0, proteinG = 30.0, carbsTotalG = 60.0, fatG = 18.0),
            ),
            listOf(Attendee("thomas", 1.5)),
        )
        store.commit("Log lunch", listOf(Change.UpsertPlanEntry(meal)))
        val view = PlanView.build(store, catalog, today, today)
        val e = view.on(today).single()
        assertTrue(e.logged)
        assertEquals(810, e.kcalFor("thomas"), "per serving × 1.5 servings")
        assertEquals(810.0, view.eatenOn("thomas", today).kcal, 0.5)
    }
}
