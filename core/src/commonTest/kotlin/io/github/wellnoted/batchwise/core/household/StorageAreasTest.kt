package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class StorageAreasTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false; classDiscriminator = "kind" }

    private val garage = StorageArea("area-garage-freezer", "Garage freezer", StorageLocation.FREEZER)
    private val shed = StorageArea("area-shed-freezer", "Shed freezer", StorageLocation.FREEZER)

    private fun item(id: String, loc: StorageLocation, areaId: String? = null, added: String = "2026-10-01") =
        InventoryItem(id, id, quantity = Quantity(2.0, MeasureUnit.ITEM), location = loc, areaId = areaId, added = added, recipeId = "stew", personId = "p")

    private fun snap(items: List<InventoryItem>, areas: List<StorageArea> = emptyList()) =
        Snapshot(data = HouseholdData(household = Household(storageAreas = areas), inventory = items))

    private fun Snapshot.apply(vararg changes: Change) = changes.fold(this) { acc, c -> c.apply(acc) }

    @Test
    fun aHouseholdWithNoAreasHasTheFourDefaultsWithStableIds() {
        val areas = StorageAreas.list(Household())
        assertEquals(listOf("area-fridge", "area-freezer", "area-pantry", "area-other"), areas.map { it.id })
        assertEquals(listOf("Fridge", "Freezer", "Pantry", "Other"), areas.map { it.name })
        assertEquals(StorageLocation.entries, areas.map { it.type })
    }

    @Test
    fun itemsWithoutAnAreaBelongToTheDefaultAreaOfTheirLocation() {
        val h = Household()
        assertEquals("area-freezer", StorageAreas.areaOf(h, item("a", StorageLocation.FREEZER)).id)
        assertEquals("area-pantry", StorageAreas.areaOf(h, item("b", StorageLocation.PANTRY)).id)
        // An area that is gone, or of another type than the item's location, falls back too.
        assertEquals("area-fridge", StorageAreas.areaOf(h, item("c", StorageLocation.FRIDGE, "area-gone")).id)
        assertEquals("area-freezer", StorageAreas.areaOf(Household(storageAreas = StorageAreas.DEFAULTS + garage), item("d", StorageLocation.FREEZER, "area-fridge")).id)
    }

    @Test
    fun firstAddWritesTheDefaultsOutWithTheNewAreaAndNothingDuplicates() {
        val s = snap(emptyList())
        val once = s.apply(Change.UpsertStorageArea(garage))
        assertEquals(listOf("area-fridge", "area-freezer", "area-pantry", "area-other", "area-garage-freezer"), once.data.household.storageAreas.map { it.id })
        // Two phones doing the same thing independently arrive at the same list.
        val twice = once.apply(Change.UpsertStorageArea(StorageArea("area-freezer", "Freezer", StorageLocation.FREEZER)))
        assertEquals(once.data.household.storageAreas, twice.data.household.storageAreas)
    }

    @Test
    fun resolveByIdOrNameIgnoringCaseAndListsTheValidOnesOtherwise() {
        val areas = StorageAreas.DEFAULTS + garage
        assertEquals(garage, StorageAreas.resolve(areas, "area-garage-freezer"))
        assertEquals(garage, StorageAreas.resolve(areas, "  garage FREEZER "))
        assertEquals("area-freezer", StorageAreas.resolve(areas, "freezer").id)
        val e = assertFailsWith<IllegalArgumentException> { StorageAreas.resolve(areas, "cellar") }
        assertTrue("area-garage-freezer" in e.message!! && "area-fridge" in e.message!!, e.message)
        val dup = areas + StorageArea("area-x", "freezer", StorageLocation.FREEZER)
        assertTrue("more than one" in assertFailsWith<IllegalArgumentException> { StorageAreas.resolve(dup, "Freezer") }.message!!)
        assertEquals("area-freezer", StorageAreas.resolve(dup, "area-freezer").id)
    }

    @Test
    fun namesAreUniqueIgnoringCase() {
        val areas = StorageAreas.DEFAULTS + garage
        assertFailsWith<IllegalArgumentException> { StorageAreas.requireName(areas, "garage freezer") }
        assertFailsWith<IllegalArgumentException> { StorageAreas.requireName(areas, "  ") }
        assertEquals("Garage freezer", StorageAreas.requireName(areas, "Garage freezer", except = garage.id))
        assertEquals("area-garage-freezer-2", StorageAreas.newId(areas, "Garage Freezer"))
    }

    @Test
    fun renamingKeepsTheIdAndWhereItemsAre() {
        val s = snap(listOf(item("a", StorageLocation.FREEZER, garage.id)), StorageAreas.DEFAULTS + garage)
        val renamed = s.apply(Change.UpsertStorageArea(garage.copy(name = "Basement freezer", type = StorageLocation.FRIDGE)))
        val a = renamed.data.household.storageAreas.first { it.id == garage.id }
        assertEquals("Basement freezer", a.name)
        assertEquals(StorageLocation.FREEZER, a.type) // a type never changes
        assertEquals(garage.id, StorageAreas.areaOf(renamed.data.household, renamed.data.inventory[0]).id)
    }

    @Test
    fun removingAnAreaWithItemsRefusesWithTheCountAndTheOthers() {
        val s = snap(listOf(item("a", StorageLocation.FREEZER, garage.id), item("b", StorageLocation.FREEZER, garage.id)), StorageAreas.DEFAULTS + garage)
        val e = assertFailsWith<IllegalArgumentException> { StorageAreas.removal(s, garage, null, "2026-10-30") }
        assertTrue("2 items" in e.message!!, e.message)
        assertTrue("area-fridge" in e.message!! && "area-pantry" in e.message!!, e.message)
    }

    @Test
    fun removingAnAreaWithMoveMovesItemsInTheSameWrite() {
        val s = snap(listOf(item("a", StorageLocation.FREEZER, garage.id), item("b", StorageLocation.FREEZER)), StorageAreas.DEFAULTS + garage + shed)
        val after = s.apply(*StorageAreas.removal(s, garage, shed, "2026-10-30").toTypedArray())
        assertEquals(listOf("area-freezer", "area-shed-freezer", "area-pantry", "area-other", "area-fridge").sorted(), after.data.household.storageAreas.map { it.id }.sorted())
        assertEquals("area-shed-freezer", after.data.inventory.first { it.id == "a" }.areaId)
        assertTrue(after.data.household.storageAreas.none { it.id == garage.id })
        assertEquals(2, after.data.inventory.size)
    }

    @Test
    fun removalUndoRestoresTheListAndTheItems() {
        val s = snap(listOf(item("a", StorageLocation.FREEZER, garage.id)), StorageAreas.DEFAULTS + garage)
        val changes = StorageAreas.removal(s, garage, StorageAreas.DEFAULTS[1], "2026-10-30")
        var state = s
        val inverses = changes.map { c -> c.inverse(state).also { state = c.apply(state) } }
        val back = inverses.asReversed().flatten().fold(state) { acc, c -> c.apply(acc) }
        assertEquals(s, back)
    }

    @Test
    fun theLastAreaOfATypeOnlyGoesOnceItsItemsAreMoved() {
        val s = snap(listOf(item("a", StorageLocation.FREEZER)))
        val freezer = StorageAreas.DEFAULTS[1]
        val e = assertFailsWith<IllegalArgumentException> { StorageAreas.removal(s, freezer, null, "2026-10-30") }
        assertTrue("last freezer area" in e.message!!, e.message)
        // Moved to the fridge, the item thaws, and the freezer area can go.
        val after = s.apply(*StorageAreas.removal(s, freezer, StorageAreas.DEFAULTS[0], "2026-10-30").toTypedArray())
        assertEquals(StorageLocation.FRIDGE, after.data.inventory[0].location)
        assertEquals("2026-10-30", after.data.inventory[0].storedOn)
        // With nothing in it, the last area of a type may go.
        val empty = snap(emptyList())
        assertEquals(1, StorageAreas.removal(empty, freezer, null, "2026-10-30").size)
        assertFailsWith<IllegalArgumentException> { StorageAreas.removal(s, freezer, freezer, "2026-10-30") }
    }

    @Test
    fun movingBetweenTwoFreezersKeepsTheClockButFreezingAndThawingRestartIt() {
        val areas = StorageAreas.DEFAULTS + garage + shed
        val s = snap(listOf(item("a", StorageLocation.FREEZER, garage.id).copy(storedOn = "2026-09-01"), item("f", StorageLocation.FRIDGE)), areas)
        val toShed = s.apply(Change.MoveInventory("a", StorageLocation.FREEZER, "2026-10-30", area = shed.id))
        assertEquals("area-shed-freezer", toShed.data.inventory.first { it.id == "a" }.areaId)
        assertEquals("2026-09-01", toShed.data.inventory.first { it.id == "a" }.storedOn)
        // Same area again: nothing happens.
        assertEquals(toShed, toShed.apply(Change.MoveInventory("a", StorageLocation.FREEZER, "2026-10-30", area = shed.id)))
        // Fridge to a freezer area freezes it today, and the use-by moves out with it.
        val frozen = s.apply(Change.MoveInventory("f", StorageLocation.FREEZER, "2026-10-30", area = garage.id))
        val f = frozen.data.inventory.first { it.id == "f" }
        assertEquals(StorageLocation.FREEZER, f.location)
        assertEquals("2026-10-30", f.storedOn)
        val fridgeKeep = ShelfLife.useBy(s.data.inventory.first { it.id == "f" }, null, null).date
        val frozenKeep = ShelfLife.useBy(f, null, null).date
        assertTrue(frozenKeep!! > fridgeKeep!!, "frozen $frozenKeep should outlast fridge $fridgeKeep")
        // And thaws back into the fridge.
        val thawed = frozen.apply(Change.MoveInventory("f", StorageLocation.FRIDGE, "2026-11-05", area = "area-fridge"))
        assertEquals("area-fridge", thawed.data.inventory.first { it.id == "f" }.areaId)
        assertEquals("2026-11-05", thawed.data.inventory.first { it.id == "f" }.storedOn)
    }

    @Test
    fun aPartialMoveIntoAnotherAreaSplitsIntoThatArea() {
        val areas = StorageAreas.DEFAULTS + garage
        val s = snap(listOf(item("stew", StorageLocation.FRIDGE)), areas)
        val after = s.apply(Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-30", count = 1.0, newId = "stew-garage", area = garage.id))
        assertEquals(1.0, after.data.inventory.first { it.id == "stew" }.quantity!!.amount)
        val moved = after.data.inventory.first { it.id == "stew-garage" }
        assertEquals(garage.id, moved.areaId)
        assertEquals(StorageLocation.FREEZER, moved.location)
    }

    @Test
    fun anOlderPhoneSavingAnItemWithoutItsAreaKeepsTheAreaWhileTheTypeIsTheSame() {
        val s = snap(listOf(item("a", StorageLocation.FREEZER, garage.id)), StorageAreas.DEFAULTS + garage)
        val oldPhone = item("a", StorageLocation.FREEZER, null).copy(note = "edited")
        val kept = s.apply(Change.UpsertInventoryItem(oldPhone)).data.inventory[0]
        assertEquals(garage.id, kept.areaId)
        assertEquals("edited", kept.note)
        // If that phone moved it to another type the area is not carried over; it falls to the new type's default.
        val moved = s.apply(Change.UpsertInventoryItem(oldPhone.copy(location = StorageLocation.FRIDGE))).data.inventory[0]
        assertNull(moved.areaId)
        assertEquals("area-fridge", StorageAreas.areaOf(s.data.household, moved).id)
    }

    @Test
    fun oldSnapshotsAndItemsDecodeAndLandInTheDefaultAreas() {
        val old = """{"household":{"people":[]},"inventory":[{"id":"x","name":"Ice cream","location":"FREEZER"}]}"""
        val data = json.decodeFromString(HouseholdData.serializer(), old)
        assertEquals(emptyList(), data.household.storageAreas)
        assertNull(data.inventory[0].areaId)
        assertEquals("Freezer", StorageAreas.areaOf(data.household, data.inventory[0]).name)
        // And the new fields survive a round trip.
        val round = json.decodeFromString(HouseholdData.serializer(), json.encodeToString(HouseholdData.serializer(), data.copy(household = data.household.copy(storageAreas = listOf(garage)))))
        assertEquals(listOf(garage), round.household.storageAreas)
        val change = json.decodeFromString(Change.serializer(), json.encodeToString(Change.serializer(), Change.MoveInventory("x", StorageLocation.FREEZER, "2026-10-30", area = garage.id)))
        assertEquals(garage.id, (change as Change.MoveInventory).area)
        // An older MoveInventory has no area.
        val oldMove = json.decodeFromString(Change.serializer(), """{"kind":"move_inventory","id":"x","to":"FREEZER","on":"2026-10-30"}""")
        assertNull((oldMove as Change.MoveInventory).area)
    }

    @Test
    fun leftoversGoFridgeBeforeFreezerOldestFirstThenByAreaName() {
        val areas = StorageAreas.DEFAULTS + garage + shed
        val inv = listOf(
            item("shed", StorageLocation.FREEZER, shed.id),
            item("garage", StorageLocation.FREEZER, garage.id),
            item("fridge", StorageLocation.FRIDGE),
            item("older", StorageLocation.FREEZER, shed.id, added = "2026-09-01"),
        )
        val order = Leftovers.candidates("stew", "p", inv, areas).map { it.id }
        assertEquals(listOf("fridge", "older", "garage", "shed"), order)
        // The same without area knowledge is still deterministic.
        assertEquals(inv.size, Leftovers.candidates("stew", "p", inv).size)
    }

    @Test
    fun upsertingAnAreaIsUndoneByRestoringTheOldList() {
        val s = snap(emptyList())
        val c = Change.UpsertStorageArea(garage)
        val back = c.inverse(s).fold(c.apply(s)) { acc, inv -> inv.apply(acc) }
        assertEquals(s, back)
        assertEquals(emptyList(), back.data.household.storageAreas)
    }
}
