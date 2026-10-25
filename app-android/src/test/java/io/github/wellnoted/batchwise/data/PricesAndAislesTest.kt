package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PricesAndAislesTest {
    private fun args(json: String) = Json.parseToJsonElement(json) as JsonObject

    @Test
    fun aHouseholdCopyOfAUsdaFoodWinsEverywhere() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val banana = catalog.food("usda:7")!!
        assertEquals("Produce", banana.storeSection, "core files USDA foods by aisle")

        val undo = store.commit("Move bananas", listOf(Change.UpsertFood(banana.copy(storeSection = "International"))))!!
        assertEquals("International", catalog.food("usda:7")!!.storeSection)
        val hits = catalog.candidates(listOf("bananas"), 10).filter { it.id == "usda:7" }
        assertEquals(1, hits.size, "search shows the copy once, not the database's as well")
        assertEquals("International", hits.single().storeSection)

        store.undo(undo)
        assertEquals("Produce", catalog.food("usda:7")!!.storeSection, "undo goes back to the database's")
    }

    @Test
    fun equipmentAndNamesMarkedNotFoodLeaveTheReviewQueue() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val matching = Matching(store, catalog)
        store.commit(
            "Recipe",
            listOf(Change.UpsertRecipe(Recipe("r1", "Foil packets", 2.0, listOf(RecipeIngredient("Aluminum foil"), RecipeIngredient("Garnish of choice"))))),
        )
        matching.runFullPass()
        assertEquals(listOf("Garnish of choice"), store.reviewQueue().map { it.displayName }, "foil is never asked about")

        val tools = AgentTools(store, catalog, matching)
        val out = tools.execute("mark_not_food", args("""{"names": ["Garnish of choice"]}"""))
        assertFalse(out.isError, out.summary)
        assertTrue(store.reviewQueue().isEmpty())
        assertEquals(IngredientMatcher.NOT_FOOD, store.confirmedMatches()["garnish of choice"])

        matching.runFullPass()
        assertTrue(store.reviewQueue().isEmpty(), "stays out after another pass")
        assertNull(store.recipe("r1")!!.ingredients[1].foodId)
    }

    @Test
    fun receiptPricesWaitForApprovalAndKeepThePackage() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        val mekong = Stores.add(store, "Mekong")
        store.commit("Map rice", listOf(Change.UpsertProduct(Product("usda:2", mekong, "Jasmine rice", Quantity(5.0, MeasureUnit.LB), sku = "J5"))))

        val out = tools.execute(
            "record_prices",
            args("""{"store_id": "$mekong", "date": "2026-10-20", "items": [
                {"food_id": "usda:2", "name": "Three Ladies Jasmine Rice", "price_cents": 899},
                {"food_id": "usda:8", "name": "Black beans", "price_cents": 129, "package_amount": 15, "package_unit": "OZ"}]}"""),
        )
        assertFalse(out.isError, out.summary)
        assertEquals(2, out.prices!!.size)
        assertEquals(1, store.household()!!.products.size, "nothing saved before the person approves")
        assertNull(store.household()!!.products.single().priceCents)

        Prices.save(store, out.prices)
        val rice = store.household()!!.products.first { it.foodId == "usda:2" }
        assertEquals(899L, rice.priceCents)
        assertEquals(Quantity(5.0, MeasureUnit.LB), rice.packageQuantity, "keeps the mapped package size")
        assertEquals("J5", rice.sku)
        assertEquals("2026-10-20", rice.priceSeen)
        assertEquals("receipt", rice.priceSource)
        assertEquals(Quantity(15.0, MeasureUnit.OZ), store.household()!!.products.first { it.foodId == "usda:8" }.packageQuantity)

        val bad = tools.execute("record_prices", args("""{"store_id": "nowhere", "items": [{"food_id": "usda:2", "name": "Rice", "price_cents": 100}]}"""))
        assertTrue(bad.isError)
    }

    @Test
    fun pricesOlderThanSixtyDaysAreStale() {
        fun item(seen: String?) = ListItem(
            "k", "Rice", "usda:2", "walmart", "Grains", null, null,
            Product("usda:2", "walmart", "Rice", Quantity(1.0, MeasureUnit.LB), priceCents = 200, priceSeen = seen), 1,
        )
        val today = LocalDate.parse("2026-10-25")
        assertTrue(Prices.isStale(item("2026-08-01"), today))
        assertFalse(Prices.isStale(item("2026-10-01"), today))
        assertFalse(Prices.isStale(item(null), today), "older mappings have no date and aren't called out")
    }
}
