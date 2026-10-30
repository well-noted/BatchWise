package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A planned meal swapped out moves to a later day; one removed from the Week screen is gone. Recipes invented for the test. */
class MoveSwappedMealTest {
    private fun seeded(start: LocalDate): Store {
        fun d(n: Long) = start.plusDays(n).toString()
        val store = memoryStore()
        store.commit(
            "Seed",
            listOf(
                Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)),
                Change.UpsertRecipe(Recipe("bowls", "Quillon rice bowls", 4.0, emptyList(), storage = Storage(fridgeDays = 3))),
                Change.UpsertRecipe(Recipe("pasta", "Quillon pasta", 4.0, emptyList())),
                Change.UpsertRecipe(Recipe("wraps", "Quillon wraps", 4.0, emptyList())),
                // Cooked the day before: the bowls for the first lunch, pasta the next day, the third day's lunch free, pasta again on the fourth.
                Change.UpsertPlanEntry(Planning.entry(d(0), "lunch", "bowls", listOf(Attendee("a"))).copy(cookedOn = d(-1))),
                Change.UpsertPlanEntry(Planning.entry(d(1), "lunch", "pasta", listOf(Attendee("a")))),
                Change.UpsertPlanEntry(Planning.entry(d(3), "lunch", "pasta", listOf(Attendee("a")))),
                Change.UpsertInventoryItem(
                    InventoryItem("box", "Quillon rice bowls", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, recipeId = "bowls", added = d(-1), personId = "a"),
                ),
            ),
        )
        return store
    }

    @Test
    fun aSwapMovesTheMealAndOneUndoPutsItBack() {
        // Monday 2 November.
        val mon = LocalDate.parse("2026-11-02")
        val store = seeded(mon)
        val before = store.planEntries("2026-01-01", "2026-12-31")
        val bowls = before.single { (it.source as MealSource.FromRecipe).recipeId == "bowls" }

        val placed = Planning.saveAll(store, listOf(Planning.entry(mon.toString(), "lunch", "wraps", listOf(Attendee("a")))), "Quillon wraps", replacing = bowls.id, today = mon.toString())
        val moved = placed.moved.single()
        assertEquals("2026-11-04" to "lunch", moved.to.date to moved.to.occasionId)
        assertEquals("2026-11-01", store.planEntry(moved.to.id)!!.cookedOn)
        assertEquals(MealSource.FromRecipe("wraps"), store.planEntries(mon.toString(), mon.toString()).single().source)
        assertEquals(1, store.inventory().size)
        assertEquals("Quillon rice bowls moved to Wednesday lunch", Planning.movedText(store, placed.moved, mon))

        store.undo(placed.id!!)
        assertEquals(before.toSet(), store.planEntries("2026-01-01", "2026-12-31").toSet())
    }

    @Test
    fun theMessageSaysWhenItsPastItsUseByAndEditingAMealIsntASwap() {
        val mon = LocalDate.parse("2026-11-02")
        val store = seeded(mon)
        val bowls = store.planEntries(mon.toString(), mon.toString()).single()
        // Every lunch and dinner to Thursday taken: the bowls go to Friday's lunch.
        Planning.saveAll(store, listOf(Planning.entry("2026-11-04", "lunch", "pasta", listOf(Attendee("a")))), "Quillon pasta", today = mon.toString())
        Planning.saveAll(store, listOf("2026-11-02", "2026-11-03", "2026-11-04", "2026-11-05").map { Planning.entry(it, "dinner", "pasta", listOf(Attendee("a"))) }, "Quillon pasta", today = mon.toString())
        val placed = Planning.saveAll(store, listOf(Planning.entry(mon.toString(), "lunch", "wraps", listOf(Attendee("a")))), "Quillon wraps", replacing = bowls.id, today = mon.toString())
        assertEquals("2026-11-06", placed.moved.single().to.date)
        // Three days in the fridge from Sunday.
        assertEquals("Quillon rice bowls moved to Friday lunch, but it's best eaten by Wednesday", Planning.movedText(store, placed.moved, mon))

        // Moving a meal to another day from its own screen keeps it as it is, without pushing anything on.
        val pasta = store.planEntries("2026-11-03", "2026-11-03").single { it.occasionId == "lunch" }
        val edit = Planning.saveAll(store, listOf(pasta.copy(id = Planning.entryId("2026-11-07", "lunch", listOf("a")), date = "2026-11-07")), "Quillon pasta", replacing = pasta.id, today = mon.toString())
        assertTrue(edit.moved.isEmpty())
        assertNull(Planning.movedText(store, edit.moved, mon))
    }

    @Test
    fun theAssistantsSetMealMovesItAndRemoveMealDropsIt() {
        // set_meal goes by the real clock.
        val today = LocalDate.now()
        val store = seeded(today)
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        val before = store.planEntries("2000-01-01", "2999-12-31")

        val bowls = before.single { (it.source as MealSource.FromRecipe).recipeId == "bowls" }
        // Without replaces the meal out sits beside the bowls; with it, the bowls move on.
        val beside = tools.execute("set_meal", Json.parseToJsonElement("""{"date":"$today","occasion":"lunch","people":["a"],"external_name":"Coffee","kcal":50}""").jsonObject)
        assertTrue(!beside.isError && beside.result.jsonObject["moved"] == null, beside.result.toString())
        store.undo(beside.undoId!!)
        val r = tools.execute("set_meal", Json.parseToJsonElement("""{"date":"$today","occasion":"lunch","people":["a"],"external_name":"Lunch with Sam","kcal":800,"replaces":"${bowls.id}"}""").jsonObject)
        assertTrue(!r.isError, r.result.toString())
        val moved = r.result.jsonObject["moved"]!!.jsonArray.single().jsonObject
        assertEquals(today.plusDays(2).toString(), moved["date"]!!.jsonPrimitive.content)
        assertTrue(r.summary.contains("Quillon rice bowls moved to"), r.summary)
        assertEquals(4, store.planEntries("2000-01-01", "2999-12-31").size)
        store.undo(r.undoId!!)
        assertEquals(before.toSet(), store.planEntries("2000-01-01", "2999-12-31").toSet())

        // Taken off for good: the cooked meal's containers stay.
        assertTrue(!tools.execute("remove_meal", Json.parseToJsonElement("""{"entry_id":"${bowls.id}"}""").jsonObject).isError)
        assertTrue(store.planEntry(bowls.id) == null)
        assertEquals(listOf("box"), store.inventory().map { it.id })
    }

    @Test
    fun removingFromTheWeekTakesItOffAndUndoBringsItBack() {
        val mon = LocalDate.parse("2026-11-02")
        val store = seeded(mon)
        val bowls = store.planEntries(mon.toString(), mon.toString()).single()
        val id = Planning.remove(store, bowls, "Quillon rice bowls")!!
        assertNull(store.planEntry(bowls.id))
        assertTrue(store.planEntries("2026-11-01", "2026-11-30").none { (it.source as MealSource.FromRecipe).recipeId == "bowls" }, "nothing moves")
        assertEquals(listOf("box"), store.inventory().map { it.id }, "the cooked meal's containers stay as leftovers")
        assertEquals("Removed Quillon rice bowls. Its leftovers stay in the kitchen", Planning.removedText(bowls, "Quillon rice bowls"))
        assertEquals("Removed Quillon pasta", Planning.removedText(store.planEntries("2026-11-03", "2026-11-03").single(), "Quillon pasta"))
        store.undo(id)
        assertEquals(bowls, store.planEntry(bowls.id))
    }
}
