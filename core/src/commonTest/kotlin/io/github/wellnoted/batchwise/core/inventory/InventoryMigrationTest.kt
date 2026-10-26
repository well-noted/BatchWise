package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.matching.FoodSearch
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.SyncChanges
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Data saved by earlier versions keeps loading, and the migration fills in what it lacks. */
class InventoryMigrationTest {
    // Configured like the server's and the app's Json.
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }

    @Test
    fun oldHouseholdFilesAndFeedEventsStillLoad() {
        // household.json and a sync event as earlier versions wrote them: no level, dates or sizes.
        val old = """
            {"inventory":[
              {"id":"i1","name":"Rice","foodId":"rice","quantity":{"amount":500.0,"unit":"G"},"location":"PANTRY"},
              {"id":"i2","name":"Chili","recipeId":"chili","quantity":{"amount":3.0,"unit":"ITEM"},"location":"FREEZER","expires":"2026-12-01"},
              {"id":"i3","name":"Tomatoes","quantity":{"amount":0.0,"unit":"CAN"}}
            ],
            "plan":[{"id":"p1","date":"2026-10-19","occasionId":"dinner","source":{"kind":"recipe","recipeId":"bowl"},"attendees":[{"personId":"thomas"}]}]}
        """.trimIndent()
        val data = json.decodeFromString(HouseholdData.serializer(), old)
        val rice = data.inventory[0]
        assertEquals(StockLevel.IN_STOCK, rice.level)
        assertNull(rice.added)
        assertTrue(!rice.restock)
        assertTrue(data.inventory[1].isLeftover)
        assertEquals("2026-12-01", ShelfLife.useBy(data.inventory[1], null).date) // a given date still wins
        assertNull(data.plan.single().cookedOn)

        val feed = """{"events":[{"seq":1,"id":"e","at":"2026-10-20T10:00:00Z","actorName":"phone","deviceId":null,"summary":"Rice",
            "changes":[{"kind":"upsert_inventory_item","item":{"id":"i1","name":"Rice","quantity":{"amount":500.0,"unit":"G"}}},{"kind":"delete_inventory_item","id":"i3"}]}],"lastSeq":1}"""
        assertEquals(2, json.decodeFromString(SyncChanges.serializer(), feed).events.single().changes.size)
    }

    @Test
    fun theMigrationDatesItemsFromTheirHistoryAndMarksEmptyOnesOut() {
        val items = listOf(
            InventoryItem("i1", "Rice", "rice", Quantity(500.0, MeasureUnit.G)),
            InventoryItem("i2", "Chili", recipeId = "chili", added = "2026-10-01"),
            InventoryItem("i3", "Tomatoes", quantity = Quantity(0.0, MeasureUnit.CAN)),
            InventoryItem("i4", "Oats"), // no history at all
        )
        val history = mapOf("i1" to "2026-09-15", "i2" to "2026-09-30", "i3" to "2026-08-01")
        val changes = InventoryMigration.changes(items, history::get)
        val after = changes.map { (it as Change.UpsertInventoryItem).item }.associateBy { it.id }
        assertEquals(setOf("i1", "i3"), after.keys)
        assertEquals("2026-09-15", after.getValue("i1").added)
        assertEquals(StockLevel.OUT, after.getValue("i3").level)
        assertEquals("2026-08-01", after.getValue("i3").added)

        // Applied, it has nothing more to do.
        val migrated = items.map { after[it.id] ?: it }
        assertTrue(InventoryMigration.changes(migrated, history::get).isEmpty())
    }

    @Test
    fun newChangesSurviveTheWire() {
        val changes: List<Change> = listOf(
            Change.AdjustInventory("i1", -1.0, "Rice"),
            Change.SetInventoryLevel("i1", StockLevel.OPENED, "2026-10-20"),
            Change.MoveInventory("i2", StorageLocation.FREEZER, "2026-10-20", 1.0, "i2-f"),
            Change.SetInventoryExpiry("i1", "2026-11-01", estimated = true),
            Change.MarkInventoryChecked(listOf("i1"), "2026-10-20"),
            Change.SetCooked(listOf("p1"), "2026-10-19"),
        )
        val text = json.encodeToString(ListSerializer(Change.serializer()), changes)
        for (kind in listOf("adjust_inventory", "set_inventory_level", "move_inventory", "set_inventory_expiry", "mark_inventory_checked", "set_cooked")) {
            assertTrue("\"kind\": \"$kind\"" in text || "\"kind\":\"$kind\"" in text, kind)
        }
        assertEquals(changes, json.decodeFromString(ListSerializer(Change.serializer()), text))
    }

    @Test
    fun itemsLinkToFoodsLikeRecipeLines() {
        val beans = InventoryFixtures.beans
        val catalog = MapFoodCatalog(listOf(Fixtures.rice, beans, Fixtures.egg))
        val matcher = IngredientMatcher(
            { tokens, _ -> listOf(Fixtures.rice, beans, Fixtures.egg).filter { f -> IngredientMatcher.tokens(f.name).any { it in tokens } } },
            memory = mapOf("pb" to "food:pb"),
        )
        val items = listOf(
            InventoryItem("a", "Large eggs", quantity = Quantity(12.0, MeasureUnit.ITEM)),
            InventoryItem("b", "PB"), // remembered
            InventoryItem("c", "Black beans"), // "black" and "beans" are both in the one bean food: confident
            InventoryItem("d", "Mystery jar"),
            InventoryItem("e", "Chili", recipeId = "chili"),
            InventoryItem("f", "Rice", foodId = "rice"),
        )
        val r = InventoryMatching.link(items, matcher)
        val linked = r.changes.map { (it as Change.UpsertInventoryItem).item }.associate { it.id to it.foodId }
        assertEquals(mapOf("a" to Fixtures.egg.id, "b" to "food:pb", "c" to beans.id), linked)
        assertEquals(listOf("Mystery jar"), r.review.map { it.name })
        assertEquals(beans.id, InventoryMatching.linked(InventoryItem("x", "black beans"), matcher).foodId)
        assertTrue(catalog.food(beans.id) != null)
    }

    @Test
    fun namesCompareByWhatIdentifiesThem() {
        assertEquals(InventoryStock.nameKey("Black beans, drained and rinsed"), InventoryStock.nameKey("black bean"))
        assertEquals(InventoryStock.nameKey("Large eggs"), InventoryStock.nameKey("eggs"))
        assertEquals(InventoryStock.nameKey("garbanzo beans"), InventoryStock.nameKey("Chickpea beans"))
        assertTrue(InventoryStock.nameKey("milk") != InventoryStock.nameKey("coconut milk"))
    }
}
