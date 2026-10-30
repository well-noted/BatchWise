package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Eating more or less than planned: the day's calories follow what was actually had. Recipes invented for the test. */
class PortionTest {
    private val monday = "2026-10-26"

    @Test
    fun havingMoreCountsMoreForThatPersonOnly() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("bowl", "Quillon bowl", 2.0, listOf(
            RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("White rice, cooked", "usda:2", 400.0, MeasureUnit.G, role = Role.CARB),
        )))))
        Planning.saveAll(store, listOf(Planning.entry(monday, "dinner", "bowl", listOf(Attendee("a"), Attendee("b")))), "Bowl")
        fun kcal(p: String) = PlanView.build(store, catalog, monday, monday).plannedOn(p, monday).kcal
        val a0 = kcal("a")
        val b0 = kcal("b")

        val entry = store.planEntries(monday, monday).single()
        Planning.setPortion(store, entry, "a", 1.5, "Quillon bowl")
        assertEquals(a0 * 1.5, kcal("a"), a0 * 0.02, "half as much again")
        assertEquals(b0, kcal("b"), 0.5, "B's portion is untouched")

        // The assistant says it the same way.
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        val out = tools.execute("set_portion", Json.parseToJsonElement("""{"entry_id":"${entry.id}","person":"b","scale":0.5}""").jsonObject)
        assertFalse(out.isError, out.result.toString())
        assertEquals(b0 * 0.5, kcal("b"), b0 * 0.02)
        assertTrue(tools.execute("set_portion", Json.parseToJsonElement("""{"entry_id":"${entry.id}","person":"zed","scale":2}""").jsonObject).isError)
    }

    @Test
    fun portionsReadPlainly() {
        assertEquals("1 portion", Planning.portionText(1.0))
        assertEquals("1¼ portions", Planning.portionText(1.25))
        assertEquals("half a portion", Planning.portionText(0.5))
        assertEquals("2 portions", Planning.portionText(2.0))
        assertEquals("1.33× portion", Planning.portionText(1.333))
    }

    @Test
    fun oneMoreBananaCountsOneBananaAndNothingElse() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("bb", "Quillon banana bowl", 2.0, listOf(
            RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Banana", "usda:7", 2.0, MeasureUnit.ITEM, role = Role.CARB),
        )))))
        Planning.saveAll(store, listOf(Planning.entry(monday, "lunch", "bb", listOf(Attendee("a")))), "Bowl")
        val entry = store.planEntries(monday, monday).single()
        fun kcal() = PlanView.build(store, catalog, monday, monday).plannedOn("a", monday).kcal
        val before = kcal()

        val portion = Planning.portionLines(store, catalog, entry, "a")!!
        val lines = portion.lines
        assertEquals(before, portion.baseKcal, 0.5)
        assertEquals(before, lines.sumOf { it.kcal }, 1.0)
        val banana = lines.single { it.name == "Banana" }
        val one = 118 * 0.89 // a medium banana in the test foods
        val undo = Planning.setPortion(store, catalog, entry, "a", 1.0, mapOf(banana.key to banana.planned!!.copy(amount = banana.planned!!.amount + 1)), "Bowl")
        assertEquals(before + one, kcal(), 2.0, "one banana more, the chicken as planned")
        assertEquals(banana.planned!!.amount + 1, Planning.portionLines(store, catalog, store.planEntry(entry.id)!!, "a")!!.lines.single { it.name == "Banana" }.had!!.amount)

        store.undo(undo!!)
        assertEquals(before, kcal(), 0.5)

        // The assistant names the ingredient; a unit that doesn't fit is refused.
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        fun call(json: String) = tools.execute("set_portion", Json.parseToJsonElement(json).jsonObject)
        assertFalse(call("""{"entry_id":"${entry.id}","person":"a","amounts":[{"ingredient":"banana","quantity":${banana.planned!!.amount + 1},"unit":"ITEM"}]}""").isError)
        assertEquals(before + one, kcal(), 2.0)
        assertTrue(call("""{"entry_id":"${entry.id}","person":"a","amounts":[{"ingredient":"banana","quantity":2,"unit":"CUP"}]}""").isError)
        assertFalse(call("""{"entry_id":"${entry.id}","person":"a","amounts":[]}""").isError, "an empty list clears them")
        assertEquals(before, kcal(), 0.5)
    }
}
