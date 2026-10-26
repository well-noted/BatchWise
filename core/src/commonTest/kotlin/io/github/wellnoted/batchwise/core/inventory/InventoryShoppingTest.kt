package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.beans
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.catalog
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.spinach
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Counts, levels and use-by dates offsetting shopping lists. */
class InventoryShoppingTest {
    private val rules = RoutingRules("walmart")
    private val builder = ShoppingListBuilder(catalog)

    private fun list(demands: List<Demand>, items: List<InventoryItem>, matches: Map<String, String> = emptyMap()) =
        builder.build(demands + InventoryStock.restockDemands(items, matches), rules, InventoryStock.of(items, catalog, matches))

    @Test
    fun countsOffsetNeedsThroughTheirUnitSize() {
        // Two 425 g cans cover 850 g of beans, though the food has no can weight.
        val cans = InventoryItem("b", "Black beans", beans.id, Quantity(2.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G))
        val need = Demand("Black beans", beans.id, Quantity(850.0, MeasureUnit.G), "e1")
        assertEquals(listOf(beans.name), list(listOf(need), listOf(cans)).coveredByInventory)

        // One can short: buy what's left.
        val one = list(listOf(need), listOf(cans.copy(quantity = Quantity(1.0, MeasureUnit.CAN)))).items.single()
        assertEquals(425.0, one.neededGrams!!, 1e-6)

        // Without a size, cans only offset needs counted in cans, and otherwise the list says they're there.
        val unsized = cans.copy(unitSize = null)
        assertTrue(list(listOf(Demand("Black beans", beans.id, Quantity(2.0, MeasureUnit.CAN))), listOf(unsized)).items.isEmpty())
        val inGrams = list(listOf(need), listOf(unsized)).items.single()
        assertTrue(inGrams.pantryCheck)
        assertEquals(listOf("2 can at home (size unknown)"), inGrams.atHome)
    }

    @Test
    fun anOpenedPackMeansCheckAndLowMeansBuy() {
        // An opened bottle may well hold 30 ml: check at home, don't buy.
        val oil = InventoryItem("o", "Olive oil", Fixtures.oil.id, Quantity(1.0, MeasureUnit.ITEM), unitSize = Quantity(500.0, MeasureUnit.ML), level = StockLevel.OPENED)
        val oilNeed = Demand("Olive oil", Fixtures.oil.id, Quantity(30.0, MeasureUnit.ML), "e1")
        val check = list(listOf(oilNeed), listOf(oil)).items.single()
        assertTrue(check.pantryCheck)
        assertEquals(listOf("1 opened at home"), check.atHome)
        // More than a whole bottle: buy, and say there's an opened one.
        val big = list(listOf(oilNeed.copy(quantity = Quantity(800.0, MeasureUnit.ML))), listOf(oil)).items.single()
        assertTrue(!big.pantryCheck)
        // Two bottles, one opened: the sealed one counts in full.
        assertEquals(listOf(Fixtures.oil.name), list(listOf(oilNeed.copy(quantity = Quantity(400.0, MeasureUnit.ML))), listOf(oil.copy(quantity = Quantity(2.0, MeasureUnit.ITEM)))).coveredByInventory)

        // Running low: nothing counts, buy it.
        val rice = InventoryItem("r", "Rice", Fixtures.rice.id, Quantity(1000.0, MeasureUnit.G), level = StockLevel.LOW)
        val low = list(listOf(Demand("Rice", Fixtures.rice.id, Quantity(200.0, MeasureUnit.G), "e1")), listOf(rice)).items.single()
        assertEquals(200.0, low.neededGrams!!, 1e-6)
        assertEquals(listOf("running low at home"), low.atHome)
        // Out: nothing at home at all.
        val out = list(listOf(Demand("Rice", Fixtures.rice.id, Quantity(200.0, MeasureUnit.G), "e1")), listOf(rice.copy(level = StockLevel.OUT))).items.single()
        assertTrue(out.atHome.isEmpty())
    }

    @Test
    fun foodThatGoesOffBeforeTheMealDoesntCoverIt() {
        val bag = InventoryItem("s", "Spinach", spinach.id, Quantity(300.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-20")
        // Use by the 25th: Monday's 200 g is covered, Friday's isn't.
        val monday = Demand("Spinach", spinach.id, Quantity(200.0, MeasureUnit.G), "mon", date = "2026-10-21")
        val friday = Demand("Spinach", spinach.id, Quantity(200.0, MeasureUnit.G), "fri", date = "2026-10-30")
        val l = list(listOf(friday, monday), listOf(bag))
        val item = l.items.single()
        assertEquals(200.0, item.neededGrams!!, 1e-6)
        assertEquals(listOf("some at home goes off first (use by 2026-10-25)"), item.atHome)
        // Both meals before the 25th: what's there goes to the earlier one first, and 100 g is still needed.
        val both = list(listOf(monday, monday.copy(sourceRef = "tue", date = "2026-10-22")), listOf(bag)).items.single()
        assertEquals(100.0, both.neededGrams!!, 1e-6)
        assertTrue(both.atHome.isEmpty())
    }

    @Test
    fun handAddedItemsAreNeverOffsetAndRegularsComeBackWhenLow() {
        val rice = InventoryItem("r", "Rice", Fixtures.rice.id, Quantity(2000.0, MeasureUnit.G))
        val extra = ExtraItem("x1", "Rice", Fixtures.rice.id, Quantity(1000.0, MeasureUnit.G)).toDemand()
        val l = list(listOf(extra, Demand("Rice", Fixtures.rice.id, Quantity(300.0, MeasureUnit.G), "e1")), listOf(rice))
        assertEquals(1000.0, l.items.single().neededGrams!!, 1e-6) // the 300 g is covered, the 1 kg asked for isn't

        val coffee = InventoryItem("c", "Coffee", quantity = Quantity(1.0, MeasureUnit.ITEM), level = StockLevel.LOW, restock = true)
        val regular = list(emptyList(), listOf(coffee)).items.single()
        assertEquals("Coffee", regular.name)
        assertTrue(!regular.pantryCheck) // "buy some", not "check you have"
        assertEquals(listOf("running low at home"), regular.notes)
        // Not a regular, or not low: nothing to buy.
        assertTrue(list(emptyList(), listOf(coffee.copy(restock = false))).items.isEmpty())
        assertTrue(list(emptyList(), listOf(coffee.copy(level = StockLevel.IN_STOCK))).items.isEmpty())
    }

    @Test
    fun unmeasuredNeedsAreCoveredByAnythingAtHomeAndNamesFindTheirFood() {
        val pepper = Demand("Black pepper", "food:pepper", null, "e1")
        val jar = InventoryItem("p", "Black pepper", quantity = Quantity(1.0, MeasureUnit.ITEM))
        // Matched by the remembered name → food choice.
        val covered = list(listOf(pepper), listOf(jar), mapOf("black pepper" to "food:pepper"))
        assertEquals(listOf("Black pepper"), covered.coveredByInventory)
        assertTrue(list(listOf(pepper), listOf(jar)).items.single().pantryCheck) // no link, so still "check you have"

        // Leftovers and items marked not food never count as ingredients.
        val chili = InventoryItem("l", "Black beans", beans.id, Quantity(3.0, MeasureUnit.ITEM), recipeId = "chili")
        assertTrue(InventoryStock.of(listOf(chili), catalog).isEmpty())
        assertTrue(InventoryStock.of(listOf(jar), catalog, mapOf("black pepper" to "none")).isEmpty())
    }

    @Test
    fun ignoringInventoryListsEverything() {
        val cans = InventoryItem("b", "Black beans", beans.id, Quantity(4.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G))
        val l = builder.build(listOf(Demand("Black beans", beans.id, Quantity(850.0, MeasureUnit.G))), rules, InventoryStock.of(listOf(cans), catalog), subtractInventory = false)
        assertEquals(850.0, l.items.single().neededGrams!!, 1e-6)
    }
}
