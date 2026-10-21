package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The phone on top of core's synced stores, extra list items and household foods. Recipes are invented. */
class CorePiecesTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private val mon = "2026-10-19"
    private val sun = "2026-10-25"

    @Test
    fun storesAreSyncedChangesAndOldLocalNamesMoveOver() {
        val store = memoryStore()
        // An earlier build kept this name on the phone only.
        store.setMeta("store_names", """{"costco":"Costco"}""")
        Stores.migrateLocalNames(store)
        assertTrue("Costco" in store.household()!!.stores.map { it.name })
        assertEquals("", store.meta("store_names"))

        assertEquals("h-mart", Stores.add(store, "H Mart"))
        val before = store.recentChanges(50).size
        Stores.add(store, "H Mart") // already has that name: nothing logged
        assertEquals(before, store.recentChanges(50).size)

        val renamed = Stores.rename(store, "h-mart", "H Mart Mesa")!!
        assertEquals("H Mart Mesa", Stores.all(store.household()!!).first { it.id == "h-mart" }.name)
        store.undo(renamed)
        assertEquals("H Mart", store.household()!!.stores.first { it.id == "h-mart" }.name)

        Stores.setDefault(store, "costco", "Costco")
        assertEquals("costco", store.household()!!.routing.defaultStoreId)
    }

    @Test
    fun handAddedItemsJoinTheListAndComeOffWhenBought() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("r", "Rice bowl", 1.0, listOf(RecipeIngredient("White rice, cooked", "usda:2", 200.0, MeasureUnit.G, role = Role.CARB))))))
        Planning.saveAll(store, listOf(Planning.entry(mon, "dinner", "r", listOf(Attendee("a")))), "Rice bowl")
        store.commit("Remember", listOf(Change.RememberMatch("rice", "usda:2", "Rice", Role.CARB)))

        Stores.add(store, "Costco")
        val (added, _) = Extras.add(
            store, catalog,
            listOf(
                ExtraItem(Extras.newId(), "Toilet paper", storeId = "costco", section = "Household"),
                ExtraItem(Extras.newId(), "Decaf coffee", quantity = Quantity(1.0, MeasureUnit.ITEM), keep = true, note = "the dark roast"),
                ExtraItem(Extras.newId(), "Rice", quantity = Quantity(1.0, MeasureUnit.KG)),
            ),
        )
        assertEquals("usda:2", added[2].foodId, "a remembered match links it to the food")

        val list = RangeList.build(store, catalog, mon, sun)
        val tp = list.list.items.single { it.name == "Toilet paper" }
        assertEquals("costco", tp.storeId)
        assertTrue(!tp.pantryCheck, "no quantity means buy some, not check the pantry")
        val coffee = list.list.items.single { it.name == "Decaf coffee" }
        assertTrue("the dark roast" in coffee.notes)
        val rice = list.list.items.filter { it.foodId == "usda:2" }
        assertEquals(1, rice.size, "the extra merges with the recipe's rice")
        assertTrue(rice.single().sources.any { it.startsWith("extra:") })

        // Bought: the one-off item goes, the kept one stays.
        assertTrue(Extras.bought(store, tp) != null)
        assertNull(Extras.bought(store, coffee))
        assertEquals(setOf("Decaf coffee", "Rice"), store.extras().map { it.name }.toSet())
    }

    @Test
    fun theAssistantAddsFoodsAndListItems() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        Stores.add(store, "Costco")

        val food = tools.execute("add_food", obj("""{"name":"Mae Ploy red curry paste","kcal":120,"protein_g":3,"carbs_g":15,"fat_g":5,"store_section":"International","match_names":["red curry paste"],"store_id":"costco","allergens":["SHELLFISH"]}"""))
        assertTrue(!food.isError, food.result.toString())
        val id = food.result.jsonObject["food_id"]!!.jsonPrimitive.content
        assertEquals("food:mae-ploy-red-curry-paste", id)
        val saved = store.food(id)!!
        assertTrue(!saved.traitsVerified, "allergens an agent gives stay unconfirmed")
        assertEquals("costco", store.household()!!.routing.byFood[id])
        assertEquals(id, store.confirmedMatches()["red curry paste"])
        // A second food with the same name gets a numbered id.
        assertEquals("food:mae-ploy-red-curry-paste-2", tools.execute("add_food", obj("""{"name":"Mae Ploy red curry paste"}""")).result.jsonObject["food_id"]!!.jsonPrimitive.content)

        val listed = tools.execute("add_to_list", obj("""{"items":[{"name":"Toilet paper","section":"Household","keep":true},{"name":"Curry paste","food_id":"$id","quantity":2,"unit":"CAN"}]}"""))
        assertTrue(!listed.isError, listed.result.toString())
        val extras = tools.execute("list_extra_items", obj("{}")).result.jsonArray
        assertEquals(2, extras.size)
        assertTrue(tools.execute("add_to_list", obj("""{"items":[{"name":"X","store_id":"nowhere"}]}""")).isError)
        val first = extras[0].jsonObject["id"]!!.jsonPrimitive.content
        assertTrue(!tools.execute("remove_from_list", obj("""{"ids":["$first"]}""")).isError)
        assertEquals(1, store.extras().size)
        assertTrue(tools.execute("remove_from_list", obj("""{"ids":["nope"]}""")).isError)
    }

    @Test
    fun serverWarningsAreKeptForTheScreens() {
        val store = memoryStore()
        val transport = object : SyncTransport {
            override fun get(path: String) = if (path == "/health") """{"status":"ok","recipes":3,"people":2,"usdaFoods":0,"warnings":["The server has no food database"]}""" else error(path)
            override fun post(path: String, body: String) = error(path)
        }
        SyncClient(store, transport, "phone-1").refreshHealth()
        assertEquals(listOf("The server has no food database"), SyncClient.warnings(store))
    }
}
