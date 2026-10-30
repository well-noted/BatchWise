package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.ui.Measures
import io.github.wellnoted.batchwise.ui.WeightUnits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Typing amounts in the chosen unit system, and several meals, moves and shares from the phone. */
class MealSlotsPhoneTest {
    private val day = "2026-11-02"

    private fun seeded(): Store = memoryStore().also {
        it.commit(
            "Seed",
            listOf(
                Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0)),
                Change.UpsertPerson(Person("b", "B", kcalOverride = 2000.0)),
                Change.UpsertRecipe(Recipe("pizza", "Quillon pizza", 4.0, emptyList())),
                Change.UpsertRecipe(Recipe("salad", "Quillon salad", 2.0, emptyList())),
            ),
        )
    }

    // ---- units, both ways

    @Test
    fun weightsAreTypedInOuncesWhenImperialAndComeBackInTheLinesOwnUnit() {
        val line = Quantity(250.0, MeasureUnit.G)
        val shown = Measures.toEntry(line, WeightUnits.OUNCES)
        assertEquals(MeasureUnit.OZ, shown.unit)
        assertEquals(250.0 / 28.349523125, shown.amount, 1e-9)
        // Typing the same ounces back gives the original grams.
        val back = Measures.fromEntry(shown.amount, MeasureUnit.G, WeightUnits.OUNCES)
        assertEquals(MeasureUnit.G, back.unit)
        assertEquals(250.0, back.amount, 1e-9)
        // 8 oz typed is 226.8 g of a gram line.
        assertEquals(226.796, Measures.fromEntry(8.0, MeasureUnit.G, WeightUnits.OUNCES).amount, 0.001)
        // A line in pounds or kilograms round-trips too.
        assertEquals(2.0, Measures.fromEntry(Measures.toEntry(Quantity(2.0, MeasureUnit.LB), WeightUnits.OUNCES).amount, MeasureUnit.LB, WeightUnits.OUNCES).amount, 1e-9)
        assertEquals(1.5, Measures.fromEntry(Measures.toEntry(Quantity(1.5, MeasureUnit.KG), WeightUnits.GRAMS).amount, MeasureUnit.KG, WeightUnits.GRAMS).amount, 1e-9)
    }

    @Test
    fun metricShowsGramsAndMillilitresAndImperialShowsFluidOuncesForMillilitres() {
        assertEquals(Quantity(454.0, MeasureUnit.G).amount, Measures.toEntry(Quantity(1.0, MeasureUnit.LB), WeightUnits.GRAMS).amount, 0.5)
        assertEquals(MeasureUnit.ML, Measures.toEntry(Quantity(1.0, MeasureUnit.CUP), WeightUnits.GRAMS).unit)

        val oil = Quantity(30.0, MeasureUnit.ML)
        val fl = Measures.toEntry(oil, WeightUnits.OUNCES)
        assertEquals(MeasureUnit.FL_OZ, fl.unit)
        assertEquals(30.0, Measures.fromEntry(fl.amount, MeasureUnit.ML, WeightUnits.OUNCES).amount, 1e-9)
        // Typed in fl oz, a litre line gets litres.
        val litre = Measures.fromEntry(33.814, MeasureUnit.L, WeightUnits.OUNCES)
        assertEquals(MeasureUnit.L, litre.unit)
        assertEquals(1.0, litre.amount, 0.001)
    }

    @Test
    fun spoonsCountsAndImperialCupsStayAsTheyAre() {
        for (u in listOf(MeasureUnit.TSP, MeasureUnit.TBSP, MeasureUnit.ITEM, MeasureUnit.SLICE, MeasureUnit.CLOVE)) {
            for (units in WeightUnits.entries) {
                assertEquals(u, Measures.entryUnit(u, units))
                assertEquals(3.0, Measures.fromEntry(3.0, u, units).amount)
                assertEquals(Quantity(2.5, u), Measures.toEntry(Quantity(2.5, u), units))
            }
        }
        assertEquals(MeasureUnit.CUP, Measures.entryUnit(MeasureUnit.CUP, WeightUnits.OUNCES))
    }

    // ---- several meals in one occasion, from the phone

    @Test
    fun aMealPlannedWhereThereIsOneSitsBesideItAndASwapStillReplaces() {
        val store = seeded()
        val first = Planning.saveAll(store, listOf(Planning.entry(day, "dinner", "pizza", listOf(Attendee("a")))), "Quillon pizza", today = day)
        assertNotNull(first.id)
        val second = Planning.saveAll(store, listOf(Planning.entry(day, "dinner", "salad", listOf(Attendee("a")))), "Quillon salad", today = day)
        assertTrue(second.moved.isEmpty())
        val ids = store.planEntries(day, day).map { it.id }
        assertEquals(listOf("$day:dinner:a", "$day:dinner:a~2"), ids)

        // The phone's swap names the meal it replaces; the replaced pizza moves on, the salad's ids stay.
        val swapped = Planning.saveAll(store, listOf(Planning.entry(day, "dinner", "salad", listOf(Attendee("a")))), "Quillon salad", replacing = "$day:dinner:a", today = day)
        assertEquals(1, swapped.moved.size)
        assertEquals(setOf("pizza", "salad"), store.planEntries(day, "2026-12-31").map { (it.source as MealSource.FromRecipe).recipeId }.toSet())
    }

    @Test
    fun movingAMealToAnotherOccasionKeepsItsStateAndUndoPutsItBack() {
        val store = seeded()
        val entry = Planning.entry(day, "dinner", "pizza", listOf(Attendee("a"))).copy(cookedOn = day, weight = 2.0)
        store.commit("Plan", listOf(Change.UpsertPlanEntry(entry)))
        val undo = Planning.moveToOccasion(store, entry, "snack1", "Quillon pizza")
        assertNotNull(undo)
        val moved = store.planEntries(day, day).single()
        assertEquals("snack1", moved.occasionId)
        assertEquals(day, moved.cookedOn)
        assertEquals(2.0, moved.weight)
        assertNull(Planning.moveToOccasion(store, moved, "snack1", "Quillon pizza"))
        assertFailsWith<IllegalArgumentException> { Planning.moveToOccasion(store, moved, "drinks", "Quillon pizza") }

        store.undo(undo)
        assertEquals(listOf(entry), store.planEntries(day, day))
    }

    @Test
    fun aShareIsSetAndClearedAndWeightsSaved() {
        val store = seeded()
        val entry = Planning.entry(day, "dinner", "pizza", listOf(Attendee("a"), Attendee("b")))
        store.commit("Plan", listOf(Change.UpsertPlanEntry(entry)))
        assertNotNull(Planning.setShareForAll(store, entry, 0.5, "Quillon pizza"))
        assertEquals(listOf(0.5, 0.5), store.planEntry(entry.id)!!.attendees.map { it.share })
        assertNotNull(Planning.setShare(store, entry, "a", null, "Quillon pizza"))
        assertEquals(listOf(null, 0.5), store.planEntry(entry.id)!!.attendees.map { it.share })
        assertNull(Planning.setShare(store, entry, "a", null, "Quillon pizza"))
        assertNotNull(Planning.setWeight(store, entry, 3.0, "Quillon pizza"))
        assertEquals(3.0, store.planEntry(entry.id)!!.weight)
        assertFailsWith<IllegalArgumentException> { Planning.setWeight(store, entry, 0.0, "x") }
        assertEquals("half of it", Planning.shareText(0.5))
        assertEquals("a third of it", Planning.shareText(1.0 / 3))
        assertEquals("½", Planning.portionChip(0.5))
        assertEquals("1½", Planning.portionChip(1.5))
    }

    // ---- the phone assistant's tools

    @Test
    fun theAssistantAddsBesideReplacesByIdMovesAndSplits() {
        val store = seeded()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        fun call(name: String, json: String) = tools.execute(name, Json.parseToJsonElement(json).jsonObject)

        assertTrue(!call("set_meal", """{"date":"$day","occasion":"dinner","people":["a"],"recipe_id":"pizza"}""").isError)
        val second = call("set_meal", """{"date":"$day","occasion":"dinner","people":["a"],"recipe_id":"salad","weight":3}""")
        assertTrue(!second.isError, second.toString())
        assertEquals(listOf("$day:dinner:a", "$day:dinner:a~2"), store.planEntries(day, day).map { it.id })
        assertEquals(3.0, store.planEntry("$day:dinner:a~2")!!.weight)

        assertTrue(call("set_meal", """{"date":"$day","occasion":"dinner","people":["a"],"recipe_id":"salad","replaces":"nope"}""").isError)
        val split = call("set_meal", """{"date":"$day","occasion":"lunch","people":["a","b"],"recipe_id":"pizza","split":2}""")
        assertTrue(!split.isError, split.toString())
        assertEquals(listOf(0.5, 0.5), store.planEntry("$day:lunch:a+b")!!.attendees.map { it.share })
        assertTrue(call("set_meal", """{"date":"$day","occasion":"lunch","people":["a"],"external_name":"Out","kcal":900,"share":0.5}""").isError)

        assertTrue(!call("move_meal", """{"entry_id":"$day:lunch:a+b","occasion":"snack1"}""").isError)
        assertEquals(setOf("dinner", "snack1"), store.planEntries(day, day).map { it.occasionId }.toSet())
        assertTrue(call("move_meal", """{"entry_id":"$day:dinner:a","occasion":"drinks"}""").isError)
    }

    @Test
    fun aShareCountsItsRealCaloriesInTheDayAndDoesNotChangeTheOtherMeal() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(io.github.wellnoted.batchwise.core.recipe.Recipe("bowl", "Quillon bowl", 2.0, listOf(
            io.github.wellnoted.batchwise.core.recipe.RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = io.github.wellnoted.batchwise.core.recipe.Role.PROTEIN),
            io.github.wellnoted.batchwise.core.recipe.RecipeIngredient("White rice, cooked", "usda:2", 400.0, MeasureUnit.G, role = io.github.wellnoted.batchwise.core.recipe.Role.CARB),
        )))))
        fun kcal() = PlanView.build(store, catalog, day, day).plannedOn("a", day).kcal
        val sized = Planning.entry(day, "dinner", "bowl", listOf(Attendee("a")))
        store.commit("Plan", listOf(Change.UpsertPlanEntry(sized)))
        val dinner = kcal()
        assertEquals(600.0, dinner, 600 * 0.05)

        // A whole bowl recipe (2 servings) as one share is far above a dinner, and counts in full.
        val whole = Planning.entry(day, "snack1", "bowl", listOf(Attendee("a", share = 1.0)))
        store.commit("Plan", listOf(Change.UpsertPlanEntry(whole)))
        val withShare = kcal()
        assertTrue(withShare - dinner > 800, "the share counts its real calories: ${withShare - dinner}")
        // Half of it counts half.
        store.commit("Plan", listOf(Change.UpsertPlanEntry(whole.copy(attendees = listOf(Attendee("a", share = 0.5))))))
        assertEquals((withShare - dinner) / 2, kcal() - dinner, 5.0)
    }
}
