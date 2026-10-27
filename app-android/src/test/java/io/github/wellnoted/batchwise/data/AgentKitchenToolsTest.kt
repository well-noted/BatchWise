package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The phone assistant's kitchen tools, with the server's names: cook, freeze, thaw, eat. Recipes invented for the test. */
class AgentKitchenToolsTest {
    // ThawPlan works from the real clock, so the plan sits on today and tomorrow.
    private val today = LocalDate.now().toString()
    private val tomorrow = LocalDate.now().plusDays(1).toString()

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun cookFreezeThawAndEatThroughTheTools() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("stew", "Quillon stew", 2.0, listOf(RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN))))))
        Planning.saveAll(store, listOf(today, tomorrow).map { Planning.entry(it, "dinner", "stew", listOf(Attendee("a"), Attendee("b"))) }, "Stew")

        // Bought chicken, then cooked the week's stew.
        val bought = tools.execute("add_purchase", obj("""{"items":[{"name":"Chicken breast","food_id":"usda:1","count":1000,"unit":"G","location":"fridge"}]}"""))
        assertFalse(bought.isError, bought.result.toString())
        val preview = tools.execute("record_cooking", obj("""{"recipe_ids":["stew"],"from":"$today","to":"$tomorrow","apply":false}"""))
        assertEquals("preview", preview.result.jsonObject["status"]!!.jsonPrimitive.content)
        assertTrue(store.inventory().none { it.isLeftover }, "a preview saves nothing")
        val cooked = tools.execute("record_cooking", obj("""{"recipe_ids":["stew"],"from":"$today","to":"$tomorrow","cooked_grams":{"stew":1200}}"""))
        assertEquals("applied", cooked.result.jsonObject["status"]!!.jsonPrimitive.content, cooked.result.toString())
        assertNotNull(cooked.undoId)

        // A's container goes in the freezer; thaw_plan then says to take it out for tomorrow.
        val box = store.inventory().first { it.isLeftover && it.personId == "a" }
        assertFalse(tools.execute("move_inventory", obj("""{"id":"${box.id}","to":"freezer"}""")).isError)
        val thaw = tools.execute("thaw_plan", obj("""{"from":"$today","to":"$tomorrow"}""")).result.jsonObject
        val step = (thaw["steps"] as JsonArray).single().jsonObject
        assertEquals(box.id, step["itemId"]!!.jsonPrimitive.content)

        // Leftovers say whose they are.
        val inv = tools.execute("get_inventory", obj("""{"location":"freezer"}""")).result.jsonArray
        assertEquals("A", inv.single().jsonObject["personName"]!!.jsonPrimitive.content)

        // Moved, then eaten tomorrow: A's container is used up.
        assertFalse(tools.execute("move_inventory", obj("""{"id":"${box.id}","to":"fridge"}""")).isError)
        val entry = store.planEntries(tomorrow, tomorrow).single()
        val ate = tools.execute("mark_eaten", obj("""{"entry_id":"${entry.id}","people":["a"]}"""))
        assertFalse(ate.isError, ate.result.toString())
        assertTrue(store.inventory().none { it.isLeftover && it.personId == "a" })
        assertTrue((entry.id to "a") in store.eaten(tomorrow, tomorrow))

        // Bad input comes back as an error the model can fix.
        assertTrue(tools.execute("move_inventory", obj("""{"id":"nope","to":"fridge"}""")).isError)
        assertTrue(tools.execute("set_inventory_level", obj("""{"items":[{"id":"${store.inventory().first().id}","level":"melted"}]}""")).isError)
    }

    @Test
    fun aMealLoggedAsEatenIsMadeThatDayInOneStep() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("toast", "Vellum toast", 1.0, listOf(RecipeIngredient("Chicken breast", "usda:1", 100.0, MeasureUnit.G, role = Role.PROTEIN))))))
        val logged = tools.execute("set_meal", obj("""{"date":"$today","occasion":"lunch","people":["a"],"recipe_id":"toast","eaten":true}"""))
        assertFalse(logged.isError)
        val entry = store.planEntries(today, today).single()
        assertEquals(today, entry.cookedOn)
        assertEquals(setOf(entry.id to "a"), store.eaten(today, today))
        // One step: undo takes the meal, the mark and the cook date away together.
        store.undo(logged.undoId!!)
        assertTrue(store.planEntries(today, today).isEmpty() && store.eaten(today, today).isEmpty())

        // Without eaten it's only planned.
        tools.execute("set_meal", obj("""{"date":"$tomorrow","occasion":"lunch","people":["a"],"recipe_id":"toast"}"""))
        assertEquals(null, store.planEntries(tomorrow, tomorrow).single().cookedOn)
    }
}
