package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pure logic behind the storage-area picker, and the phone assistant's area handling. */
class AreaEditsTest {
    private val garage = StorageArea("area-garage", "Garage freezer", StorageLocation.FREEZER)
    private val withGarage = Household(storageAreas = StorageAreas.DEFAULTS + garage)
    private fun item(id: String, loc: StorageLocation, area: String? = null) =
        InventoryItem(id, id, quantity = Quantity(3.0, MeasureUnit.ITEM), location = loc, areaId = area, added = "2026-10-01")

    @Test
    fun theListingCountsItemsPerAreaWithDefaultsForOldItems() {
        val list = AreaEdits.listing(withGarage, listOf(item("a", StorageLocation.FREEZER, garage.id), item("b", StorageLocation.FREEZER), item("c", StorageLocation.FRIDGE)))
        assertEquals(listOf("Fridge" to 1, "Freezer" to 1, "Pantry" to 0, "Other" to 0, "Garage freezer" to 1), list.map { it.area.name to it.count })
        assertEquals(4, AreaEdits.listing(null, emptyList()).size) // a phone that has never synced a household
    }

    @Test
    fun addingAndRenamingCheckTheName() {
        val add = AreaEdits.add(null, " Shed freezer ", StorageLocation.FREEZER) as Change.UpsertStorageArea
        assertEquals("Shed freezer", add.area.name)
        assertEquals("area-shed-freezer", add.area.id)
        assertFailsWith<IllegalArgumentException> { AreaEdits.add(withGarage, "garage FREEZER", StorageLocation.FREEZER) }
        assertFailsWith<IllegalArgumentException> { AreaEdits.add(withGarage, "  ", StorageLocation.FRIDGE) }
        val renamed = AreaEdits.rename(withGarage, garage, "Basement freezer") as Change.UpsertStorageArea
        assertEquals(garage.id, renamed.area.id)
        // Keeping the same name (changing only its case) is allowed; taking another area's is not.
        AreaEdits.rename(withGarage, garage, "garage freezer")
        assertFailsWith<IllegalArgumentException> { AreaEdits.rename(withGarage, garage, "Pantry") }
    }

    @Test
    fun removingNeedsAnEmptyAreaOrAPlaceToMoveTheItems() {
        val items = listOf(item("a", StorageLocation.FREEZER, garage.id))
        val refused = assertFailsWith<IllegalArgumentException> { AreaEdits.remove(withGarage, items, garage, null, "2026-10-30") }
        assertTrue("1 item" in refused.message!!, refused.message)
        val changes = AreaEdits.remove(withGarage, items, garage, StorageAreas.DEFAULTS[1], "2026-10-30")
        assertEquals(listOf("move_inventory", "delete_storage_area"), changes.map { if (it is Change.MoveInventory) "move_inventory" else "delete_storage_area" })
        assertEquals(1, AreaEdits.remove(withGarage, emptyList(), garage, null, "2026-10-30").size)
    }

    @Test
    fun freezingAndThawingTargetTheOnlyAreaOfATypeOrAsk() {
        assertEquals("area-freezer", AreaEdits.quickTarget(StorageAreas.DEFAULTS, StorageLocation.FREEZER)!!.id)
        assertNull(AreaEdits.quickTarget(withGarage.storageAreas, StorageLocation.FREEZER)) // two freezers: ask which
        assertEquals("area-fridge", AreaEdits.quickTarget(withGarage.storageAreas, StorageLocation.FRIDGE)!!.id)
    }

    @Test
    fun theAreaMoveChangeCarriesTheAreaAndSplitsOnACount() {
        val c = AreaEdits.move(item("a", StorageLocation.FRIDGE), garage, "2026-10-30", count = 1.0, newId = "a-garage") as Change.MoveInventory
        assertEquals(StorageLocation.FREEZER, c.to)
        assertEquals(garage.id, c.area)
        assertEquals(1.0, c.count)
    }

    @Test
    fun thePhoneAssistantNamesAreasFiltersByThemAndAsksWhichFreezer() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        store.commit("Areas", listOf(Change.UpsertStorageArea(garage)))
        store.commit("Stock", listOf(
            Change.UpsertInventoryItem(item("peas", StorageLocation.FREEZER, garage.id)),
            Change.UpsertInventoryItem(item("ice", StorageLocation.FREEZER)),
            Change.UpsertInventoryItem(item("milk", StorageLocation.FRIDGE)),
        ))
        fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

        val areas = tools.execute("list_areas", obj("{}")).result.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("Fridge", "Freezer", "Pantry", "Other", "Garage freezer"), areas)
        val inGarage = tools.execute("get_inventory", obj("""{"area":"garage freezer"}""")).result.jsonArray.single().jsonObject
        assertEquals("peas", inGarage["id"]!!.jsonPrimitive.content)
        assertEquals("Garage freezer", inGarage["area"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue(tools.execute("get_inventory", obj("""{"area":"cellar"}""")).isError)

        // Two freezers: a bare "freezer" is a question; naming the area moves it.
        assertTrue(tools.execute("move_inventory", obj("""{"id":"milk","to":"freezer"}""")).isError)
        assertFalse(tools.execute("move_inventory", obj("""{"id":"milk","area":"Garage freezer"}""")).isError)
        assertEquals(garage.id, store.inventory().first { it.id == "milk" }.areaId)
        assertEquals(StorageLocation.FREEZER, store.inventory().first { it.id == "milk" }.location)
    }
}
