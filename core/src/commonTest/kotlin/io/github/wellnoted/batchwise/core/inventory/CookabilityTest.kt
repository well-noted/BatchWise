package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.beans
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.burritoBowls
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.catalog
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.milk
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.omelette
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.spinach
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.tortilla
import io.github.wellnoted.batchwise.core.inventory.InventoryFixtures.wraps
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CookabilityTest {
    private val today = "2026-10-25"
    // Salt and oil are staples: always at home, never counted.
    private val household = Household(routing = RoutingRules("walmart", mapOf(Fixtures.salt.id to "home", Fixtures.oil.id to "home")))

    private val kitchen = listOf(
        InventoryItem("eggs", "Eggs", Fixtures.egg.id, Quantity(6.0, MeasureUnit.ITEM)),
        InventoryItem("spinach", "Spinach", spinach.id, Quantity(250.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-22"),
        InventoryItem("milk", "Milk", milk.id, Quantity(1.0, MeasureUnit.ITEM), level = StockLevel.OPENED, location = StorageLocation.FRIDGE, added = "2026-10-24"),
        InventoryItem("beans", "Black beans", beans.id, Quantity(1.0, MeasureUnit.CAN), unitSize = Quantity(425.0, MeasureUnit.G)),
        InventoryItem("rice", "Rice", Fixtures.rice.id, Quantity(2000.0, MeasureUnit.G)),
        InventoryItem("tortillas", "Tortillas", tortilla.id, Quantity(8.0, MeasureUnit.ITEM), level = StockLevel.OUT),
    )

    private fun pantry(items: List<InventoryItem> = kitchen, h: Household = household) = Cookability.Pantry(items, catalog, h, emptyMap(), today)

    @Test
    fun readyAlmostAndNotReady() {
        val p = pantry()
        // Eggs, spinach and some opened milk: ready. Pepper is "to taste", so it never blocks.
        val omelet = p.check(omelette)
        assertEquals(Readiness.READY, omelet.readiness)
        assertEquals(listOf("Milk"), omelet.check) // an opened carton: there's some, worth a look
        // Spinach goes off on the 27th: two days.
        assertEquals(2, omelet.soonestDaysLeft)

        // One can of beans for 850 g: one thing short. Oil and salt are staples, lime is optional.
        val bowls = p.check(burritoBowls)
        assertEquals(Readiness.ALMOST, bowls.readiness)
        val missing = bowls.missing.single()
        assertEquals("Black beans", missing.name)
        assertEquals("1 can", missing.have)

        // No chicken, tortillas are out, no broccoli, and hot sauce isn't tracked: not ready.
        val w = p.check(wraps)
        assertEquals(Readiness.NOT_READY, w.readiness)
        assertEquals(4, w.missing.size)
    }

    @Test
    fun rankingPutsReadyFirstThenWhatUsesThingsUpThenTheQuick() {
        val quickReady = omelette.copy(id = "o2", title = "Test spinach scramble", prepMinutes = 5, ingredients = omelette.ingredients.filter { it.foodId != spinach.id })
        val ranked = Cookability.rank(listOf(wraps, burritoBowls, quickReady, omelette), pantry())
        // The omelette uses spinach that's going off, so it beats the quicker scramble; the bowls are only almost ready.
        assertEquals(listOf("omelette", "o2", "bowls"), ranked.map { it.recipeId })
        assertTrue(ranked.none { it.readiness == Readiness.NOT_READY })
        assertEquals(4, Cookability.rank(listOf(wraps, burritoBowls, quickReady, omelette), pantry(), includeNotReady = true).size)

        // Cooked recently: it drops below the rest of its group.
        val recent = Cookability.rank(listOf(burritoBowls, quickReady, omelette), pantry(), recent = setOf("omelette"))
        assertEquals(listOf("o2", "omelette", "bowls"), recent.map { it.recipeId })
        assertTrue(recent[1].recent)
    }

    @Test
    fun servingsScaleTheNeedAndNamesMatchUnlinkedLines() {
        // For one serving the single can is enough.
        assertEquals(Readiness.READY, pantry().check(burritoBowls, servings = 1.0).readiness)

        // An unlinked line still finds an item with its name.
        val unlinked = omelette.copy(ingredients = omelette.ingredients.map { if (it.foodId == Fixtures.egg.id) it.copy(foodId = null) else it })
        val eggsByName = listOf(InventoryItem("e", "Eggs", quantity = Quantity(6.0, MeasureUnit.ITEM))) + kitchen.filter { it.id != "eggs" }
        assertEquals(Readiness.READY, pantry(eggsByName).check(unlinked).readiness)
        // Without one, it's missing.
        val noEggs = pantry(kitchen.filter { it.id != "eggs" }).check(unlinked)
        assertEquals(Readiness.ALMOST, noEggs.readiness)
        assertNull(noEggs.missing.single().foodId)
    }
}
