package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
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

/** The inventory changes: what they do, their keys, exact undo, merging, and their whole-record form for sync. */
class InventoryChangesTest {
    private val beans = InventoryItem("beans", "Black beans", "food:beans", Quantity(3.0, MeasureUnit.CAN), added = "2026-10-01")
    private val oil = InventoryItem("oil", "Olive oil", "olive_oil", Quantity(1.0, MeasureUnit.ITEM), level = StockLevel.OPENED, opened = "2026-10-10")
    private val rice = InventoryItem("rice", "Rice", "rice", Quantity(900.0, MeasureUnit.G))
    private val stew = InventoryItem("stew", "Lentil stew", recipeId = "stew", personId = "thomas", quantity = Quantity(4.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-20")
    private val salt = InventoryItem("salt", "Salt")
    private val dinner = PlanEntry("e1", "2026-10-21", "dinner", MealSource.FromRecipe("stew"), listOf(Attendee("thomas")))

    private val s = Snapshot(data = HouseholdData(inventory = listOf(beans, oil, rice, stew, salt), plan = listOf(dinner)))

    private fun Snapshot.item(id: String) = data.inventory.first { it.id == id }

    private val all: List<Change> = listOf(
        Change.AdjustInventory("beans", -1.0, "Black beans"),
        Change.AdjustInventory("beans", -5.0),
        Change.AdjustInventory("rice", 250.0),
        Change.AdjustInventory("salt", 2.0),
        Change.SetInventoryLevel("oil", StockLevel.LOW, "2026-10-22"),
        Change.SetInventoryLevel("beans", StockLevel.OPENED, "2026-10-22"),
        Change.SetInventoryLevel("beans", StockLevel.OUT, "2026-10-22"),
        Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22"),
        Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22", count = 2.0, newId = "stew-frozen"),
        Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22", count = 1.0, newId = "beans"), // a different unit: nothing moves
        Change.SetInventoryExpiry("rice", "2027-01-01"),
        Change.SetInventoryExpiry("oil", "2026-12-01", estimated = true),
        Change.MarkInventoryChecked(listOf("beans", "rice"), "2026-10-22", listOf("Black beans", "Rice")),
        Change.SetCooked(listOf("e1"), "2026-10-20"),
    )

    @Test
    fun everyInventoryChangeIsExactlyReversible() {
        for (c in all) {
            val after = c.apply(s)
            assertEquals(s, c.inverse(s).fold(after) { acc, inv -> inv.apply(acc) }, "inverse of ${c.describe()}")
        }
        // As one batch, inverses replayed in reverse order.
        var state = s
        val inverses = mutableListOf<List<Change>>()
        for (c in all) {
            inverses += c.inverse(state)
            state = c.apply(state)
        }
        assertEquals(s, inverses.asReversed().flatten().fold(state) { acc, inv -> inv.apply(acc) })
    }

    @Test
    fun wholeRecordFormReachesTheSameStateAndReappliesHarmlessly() {
        for (c in all) {
            val records = c.wholeRecords(s)
            assertTrue(records.all { it is Change.UpsertInventoryItem || it is Change.DeleteInventoryItem || it is Change.UpsertPlanEntry }, c.describe())
            val once = records.fold(s) { acc, r -> r.apply(acc) }
            assertEquals(c.apply(s), once, "whole records of ${c.describe()}")
            assertEquals(once, records.fold(once) { acc, r -> r.apply(acc) }, "applying ${c.describe()} twice")
        }
        // A change that does nothing has nothing to send.
        assertTrue(Change.AdjustInventory("nope", -1.0).wholeRecords(s).isEmpty())
        assertTrue(Change.SetInventoryLevel("salt", StockLevel.IN_STOCK, "2026-10-22").wholeRecords(s).isEmpty())
    }

    @Test
    fun theyMergeAndNameTheirRecords() {
        assertTrue(all.all { it.mergeable })
        assertTrue(!Change.UpsertInventoryItem(beans).mergeable && !Change.DeleteInventoryItem("beans").mergeable)
        assertEquals(setOf("inventory:beans"), Change.AdjustInventory("beans", -1.0).keys(s))
        assertEquals(setOf("inventory:stew", "inventory:stew-frozen"), Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22", 2.0, "stew-frozen").keys(s))
        assertEquals(setOf("inventory:stew"), Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22").keys(s))
        assertEquals(setOf("inventory:beans", "inventory:rice"), Change.MarkInventoryChecked(listOf("beans", "rice"), "2026-10-22").keys(s))
        assertEquals(setOf("plan:e1"), Change.SetCooked(listOf("e1"), "2026-10-20").keys(s))

        // Two phones each using a can: both count, in either order.
        val a = Change.AdjustInventory("beans", -1.0)
        val b = Change.AdjustInventory("beans", -1.0)
        assertEquals(1.0, b.apply(a.apply(s)).item("beans").quantity!!.amount)
    }

    @Test
    fun adjustingCountsStopsAtZeroAndComesBack() {
        val out = Change.AdjustInventory("beans", -5.0).apply(s).item("beans")
        assertEquals(0.0, out.quantity!!.amount)
        assertEquals(StockLevel.OUT, out.level)
        val back = Change.AdjustInventory("beans", 2.0).apply(Snapshot(data = HouseholdData(inventory = listOf(out)))).item("beans")
        assertEquals(2.0, back.quantity!!.amount)
        assertEquals(StockLevel.IN_STOCK, back.level)

        // An opened bottle stays opened when another goes in; using the last one clears the opened date.
        val oil2 = Change.AdjustInventory("oil", 1.0).apply(s).item("oil")
        assertEquals(StockLevel.OPENED, oil2.level)
        val noOil = Change.AdjustInventory("oil", -1.0).apply(s).item("oil")
        assertEquals(StockLevel.OUT, noOil.level)
        assertNull(noOil.opened)

        // No dust: 0.1 + 0.2 is 0.3.
        val dust = listOf(0.1, 0.2).fold(Snapshot(data = HouseholdData(inventory = listOf(beans.copy(quantity = Quantity(0.0, MeasureUnit.CAN)))))) { acc, by ->
            Change.AdjustInventory("beans", by).apply(acc)
        }
        assertEquals(0.3, dust.item("beans").quantity!!.amount)

        // Something nobody counted starts a count when units go in, and taking from it changes nothing.
        assertEquals(Quantity(2.0, MeasureUnit.ITEM), Change.AdjustInventory("salt", 2.0).apply(s).item("salt").quantity)
        assertEquals(s, Change.AdjustInventory("salt", -1.0).apply(s))
        assertEquals("Use 1 of Black beans", Change.AdjustInventory("beans", -1.0, "Black beans").describe())
        assertEquals("Add 0.5 to rice", Change.AdjustInventory("rice", 0.5).describe())
    }

    @Test
    fun levelsKeepTheCountHonest() {
        val opened = Change.SetInventoryLevel("beans", StockLevel.OPENED, "2026-10-22").apply(s).item("beans")
        assertEquals("2026-10-22", opened.opened)
        assertEquals(3.0, opened.quantity!!.amount)
        // Opening something already open keeps the first date.
        assertEquals("2026-10-10", Change.SetInventoryLevel("oil", StockLevel.OPENED, "2026-10-22").apply(s).item("oil").opened)

        val out = Change.SetInventoryLevel("beans", StockLevel.OUT, "2026-10-22").apply(s).item("beans")
        assertEquals(0.0, out.quantity!!.amount)
        // Saying it's low (or back) after it ran out means there's one again.
        val outState = Snapshot(data = HouseholdData(inventory = listOf(out)))
        assertEquals(1.0, Change.SetInventoryLevel("beans", StockLevel.LOW, "2026-10-23").apply(outState).item("beans").quantity!!.amount)
        val restocked = Change.SetInventoryLevel("oil", StockLevel.IN_STOCK, "2026-10-23").apply(s).item("oil")
        assertNull(restocked.opened)
        assertEquals("Running low: Olive oil", Change.SetInventoryLevel("oil", StockLevel.LOW, "2026-10-22", "Olive oil").describe())
        assertFailsWith<IllegalArgumentException> { Change.SetInventoryLevel("oil", StockLevel.LOW, "22/10/2026") }
    }

    @Test
    fun movingRestartsTheClockAndCanSplit() {
        val all = Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22").apply(s).item("stew")
        assertEquals(StorageLocation.FREEZER, all.location)
        assertEquals("2026-10-22", all.storedOn)

        val split = Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22", count = 2.0, newId = "stew-frozen").apply(s)
        assertEquals(2.0, split.item("stew").quantity!!.amount)
        assertEquals(StorageLocation.FRIDGE, split.item("stew").location)
        val frozen = split.item("stew-frozen")
        assertEquals(StorageLocation.FREEZER, frozen.location)
        assertEquals(2.0, frozen.quantity!!.amount)
        assertEquals("stew", frozen.recipeId)
        assertEquals("thomas", frozen.personId)

        // Moving more into the same item adds to it.
        val again = Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-23", count = 1.0, newId = "stew-frozen").apply(split)
        assertEquals(3.0, again.item("stew-frozen").quantity!!.amount)
        assertEquals(1.0, again.item("stew").quantity!!.amount)
        // Without a new id, the split gets one from the place.
        assertEquals("stew-freezer", Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22", count = 1.0).splitId)
        assertEquals("Move 2 of Lentil stew to the freezer", Change.MoveInventory("stew", StorageLocation.FREEZER, "2026-10-22", 2.0, name = "Lentil stew").describe())
    }

    @Test
    fun expiryAndChecksAndCookedMarks() {
        val given = Change.SetInventoryExpiry("rice", "2027-01-01").apply(s).item("rice")
        assertEquals("2027-01-01", given.expires)
        assertTrue(!given.expiresEstimated)
        val guess = Change.SetInventoryExpiry("rice", "2027-01-01", estimated = true).apply(s).item("rice")
        assertTrue(guess.expiresEstimated)
        val cleared = Change.SetInventoryExpiry("rice", null, estimated = true).apply(Snapshot(data = HouseholdData(inventory = listOf(guess)))).item("rice")
        assertNull(cleared.expires)
        assertTrue(!cleared.expiresEstimated)

        val checked = Change.MarkInventoryChecked(listOf("beans", "rice", "gone"), "2026-10-22").apply(s)
        assertEquals("2026-10-22", checked.item("beans").checked)
        assertEquals("2026-10-22", checked.item("rice").checked)
        assertEquals("Still have Black beans, Rice", Change.MarkInventoryChecked(listOf("beans", "rice"), "2026-10-22", listOf("Black beans", "Rice")).describe())

        val cooked = Change.SetCooked(listOf("e1"), "2026-10-20").apply(s).data.plan.single()
        assertEquals("2026-10-20", cooked.cookedOn)
        assertTrue(cooked.fromContainer)
        assertNull(Change.SetCooked(listOf("e1"), null).apply(Snapshot(data = HouseholdData(plan = listOf(cooked)))).data.plan.single().cookedOn)
        assertEquals("Cooked on 2026-10-20: 2 meals", Change.SetCooked(listOf("a", "b"), "2026-10-20").describe())
    }
}
