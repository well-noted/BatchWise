package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.cooking.CookedSplit
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PortionsAndStoresTest {
    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun aCookedBatchSplitsByEachPersonsShare() {
        // 700 and 380 kcal portions over two days each, from a 5 lb 2.5 oz pot.
        val grams = (5 * 16 + 2.5) * 28.349523125
        val split = CookedSplit.split(grams, listOf(CookedSplit.Share("thomas", 2, 700.0), CookedSplit.Share("ande", 2, 380.0)))
        assertEquals(grams, split.sumOf { it.totalGrams }, 0.01)
        val (t, a) = split
        assertTrue(abs(t.perPortionGrams / a.perPortionGrams - 700.0 / 380.0) < 1e-9)
        assertEquals(t.totalGrams / 2, t.perPortionGrams, 1e-9)
        assertTrue(CookedSplit.split(0.0, listOf(CookedSplit.Share("x", 1, 1.0))).isEmpty())
    }

    @Test
    fun aRecipeWithNoNutritionIsBoughtAsWrittenForTheServingsPlanned() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        // Lines without foods, so there's nothing to portion by.
        val stew = Recipe("s", "Stew", 4.0, listOf(RecipeIngredient("Mystery beans", null, 400.0, MeasureUnit.G), RecipeIngredient("Salt", null, null, null)))
        store.commit("Recipe", listOf(Change.UpsertRecipe(stew)))
        Planning.saveAll(store, listOf("2026-10-20", "2026-10-21").map { Planning.entry(it, "dinner", "s", listOf(Attendee("a"), Attendee("b"))) }, "Stew")

        val list = RangeList.build(store, catalog, "2026-10-19", "2026-10-25")
        val beans = list.list.items.single { it.name.contains("beans", ignoreCase = true) }
        assertEquals(400.0, beans.needed!!.amount, 0.01) // 4 servings planned of a 4-serving recipe
        assertTrue(list.problems.any { "as written" in it }, list.problems.toString())
    }

    @Test
    fun theAssistantAddsAStoreAndMovesFoodsThere() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        val tools = AgentTools(store, catalog, Matching(store, catalog))

        val added = tools.execute("add_store", obj("""{"name":"Costco"}"""))
        assertEquals("costco", added.result.jsonObject["store_id"]!!.jsonPrimitive.content)
        assertTrue(tools.execute("route_food", obj("""{"food_id":"usda:2","store_id":"nowhere"}""")).isError)

        val moved = tools.execute("route_food", obj("""{"food_id":"usda:2","store_id":"costco"}"""))
        assertTrue(!moved.isError && moved.undoId != null)
        assertEquals("costco", store.household()!!.routing.byFood["usda:2"])
        assertTrue("usda:2" in tools.execute("list_stores", obj("{}")).result.toString())

        tools.execute("route_food", obj("""{"food_id":"usda:3","store_id":"home"}"""))
        assertEquals(listOf("usda:3"), Stores.foodsAt(store.household()!!)[Stores.HOME])

        tools.execute("route_food", obj("""{"food_id":"usda:2"}"""))
        assertTrue("usda:2" !in store.household()!!.routing.byFood)
    }
}
