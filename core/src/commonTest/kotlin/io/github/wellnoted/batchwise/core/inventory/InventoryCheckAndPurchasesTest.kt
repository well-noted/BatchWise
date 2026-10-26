package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.beans
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.catalog
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.milk
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InventoryCheckAndPurchasesTest {
    private val today = "2026-10-25"

    @Test
    fun theCheckAsksAFewThingsMostPressingFirst() {
        val items = listOf(
            InventoryItem("milk", "Milk", milk.id, Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-10"),
            InventoryItem("jam", "Strawberry jam", level = StockLevel.OPENED, opened = "2026-10-01", location = StorageLocation.FRIDGE, added = "2026-09-20"),
            InventoryItem("rice", "Rice", Fixtures.rice.id, Quantity(1000.0, MeasureUnit.G), added = "2026-08-01"),
            InventoryItem("pasta", "Pasta", added = "2026-10-20"), // added recently: nothing to ask
            InventoryItem("oats", "Oats", checked = "2026-10-24", added = "2026-01-01"), // just confirmed
            InventoryItem("old", "Flour"), // from before dates were kept
            InventoryItem("gone", "Bread", level = StockLevel.OUT, added = "2026-01-01"),
            InventoryItem("dated", "Yogurt", expires = "2026-10-23", location = StorageLocation.FRIDGE, added = "2026-10-15"),
        )
        val qs = InventoryCheck.questions(items, catalog, today = today)
        assertEquals(listOf("milk", "dated", "jam", "old", "rice"), qs.map { it.itemId })
        assertEquals(CheckReason.PAST_USE_BY, qs[0].reason)
        assertTrue(qs[0].question.contains("probably past its best"), qs[0].question) // an estimate
        assertTrue(qs[1].question.contains("2026-10-23"), qs[1].question) // a given date
        assertEquals(CheckReason.OPENED_A_WHILE, qs[2].reason)
        assertEquals(CheckReason.NOT_SEEN, qs[3].reason)
        assertTrue(qs[4].question.contains("1000 g"), qs[4].question)
        assertEquals(2, InventoryCheck.questions(items, catalog, today = today, limit = 2).size)
    }

    private var n = 0
    private fun ids() = { "p${++n}" }

    @Test
    fun purchasesJoinWhatKeepsAndStartFreshWhatDoesnt() {
        val cans = InventoryItem("beans", "Black beans", beans.id, Quantity(1.0, MeasureUnit.CAN), level = StockLevel.LOW, added = "2026-09-01", restock = true)
        val oldMilk = InventoryItem("milk", "Milk", milk.id, Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-20")
        val s = Snapshot(data = HouseholdData(inventory = listOf(cans, oldMilk)))
        val changes = Purchases.changes(
            listOf(
                Purchase("Black beans", beans.id, Quantity(2.0, MeasureUnit.CAN)),
                Purchase("Milk", milk.id),
                Purchase("Greek yogurt", expires = "2026-11-05"),
                Purchase("Spaghetti", unitSize = Quantity(1.0, MeasureUnit.LB)),
                Purchase("Spaghetti", unitSize = Quantity(1.0, MeasureUnit.LB)),
            ),
            s.data.inventory, catalog, today, ids(),
        )
        val after = changes.fold(s) { acc, c -> c.apply(acc) }
        val inv = after.data.inventory.associateBy { it.id }
        // Cans keep: they join the low one, which is now an opened one plus two more.
        assertEquals(3.0, inv.getValue("beans").quantity!!.amount)
        assertEquals(StockLevel.OPENED, inv.getValue("beans").level)
        // New milk gets its own item and today's date; the old carton keeps its own.
        val newMilk = after.data.inventory.single { it.foodId == milk.id && it.id != "milk" }
        assertEquals(today, newMilk.added)
        assertEquals(StorageLocation.FRIDGE, newMilk.location)
        assertEquals(Quantity(1.0, MeasureUnit.ITEM), newMilk.quantity)
        // Yogurt goes in the fridge with its printed date; the second spaghetti joins the first one bought today.
        val yogurt = after.data.inventory.single { it.name == "Greek yogurt" }
        assertEquals(StorageLocation.FRIDGE, yogurt.location)
        assertEquals("2026-11-05", yogurt.expires)
        val spaghetti = after.data.inventory.single { it.name == "Spaghetti" }
        assertEquals(2.0, spaghetti.quantity!!.amount)
        assertEquals(StorageLocation.PANTRY, spaghetti.location)
        assertEquals(Quantity(1.0, MeasureUnit.LB), spaghetti.unitSize)

        assertFailsWith<IllegalArgumentException> { Purchases.changes(listOf(Purchase(" ")), emptyList(), catalog, today, ids()) }
    }

    @Test
    fun scanningTheSameBarcodeAddsToItsItem() {
        val jar = InventoryItem("jar", "Peanut butter", barcode = "0001112223334", quantity = Quantity(1.0, MeasureUnit.ITEM), added = "2026-09-01")
        val changes = Purchases.changes(listOf(Purchase("Crunchy PB", barcode = "0001112223334")), listOf(jar), catalog, today, ids())
        assertEquals(listOf<Change>(Change.AdjustInventory("jar", 1.0, "Peanut butter")), changes)
    }

    @Test
    fun aBoughtListLineBecomesAPurchase() {
        val pack = Product(Fixtures.chicken.id, "walmart", "Chicken breasts 2.5 lb", Quantity(2.5, MeasureUnit.LB))
        val line = ListItem(Fixtures.chicken.id, "Chicken breast", Fixtures.chicken.id, "walmart", "Meat", 900.0, Quantity(900.0, MeasureUnit.G), pack, 1)
        assertEquals(Purchase("Chicken breast", Fixtures.chicken.id, Quantity(1.0, MeasureUnit.ITEM), unitSize = Quantity(2.5, MeasureUnit.LB)), Purchases.fromListItem(line))
        val loose = line.copy(product = null, packages = null)
        assertEquals(Purchase("Chicken breast", Fixtures.chicken.id, Quantity(1.0, MeasureUnit.ITEM), unitSize = Quantity(900.0, MeasureUnit.G)), Purchases.fromListItem(loose))
        val eggs = loose.copy(needed = Quantity(12.0, MeasureUnit.ITEM))
        assertEquals(Quantity(12.0, MeasureUnit.ITEM), Purchases.fromListItem(eggs).quantity)
    }
}
