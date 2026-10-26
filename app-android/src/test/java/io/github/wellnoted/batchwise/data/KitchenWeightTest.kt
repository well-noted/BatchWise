package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals

/** Packs with a weight on them are kept as that weight, so using some leaves the rest. Foods invented or from the test database. */
class KitchenWeightTest {
    private val today = "2026-10-26"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        return store to catalog
    }

    @Test
    fun aBagOfRiceIsItsWeightAndCookingTakesWhatWasUsed() {
        val (store, catalog) = setUp()
        store.commit("Add", Kitchen.addChanges(store, catalog, Purchase("Rice", foodId = "usda:2", quantity = Quantity(1.0, MeasureUnit.ITEM), unitSize = Quantity(24.0, MeasureUnit.OZ)), today))
        val rice = store.inventory().single()
        assertEquals(Quantity(24.0, MeasureUnit.OZ), rice.quantity)
        assertEquals(Quantity(24.0, MeasureUnit.OZ), rice.unitSize, "the pack size is kept for switching back")

        // A recipe that uses 12 oz.
        val recipe = Recipe("pilaf", "Quillon pilaf", 1.0, listOf(RecipeIngredient("Rice", "usda:2", 12.0, MeasureUnit.OZ, role = Role.CARB)))
        store.commit("Recipe", listOf(Change.UpsertRecipe(recipe)))
        Cook.commit(store, Cook.planUnplanned(store, catalog, recipe, today, leftovers = 0), "Cooked")
        assertEquals(12.0, store.inventory().single { it.id == rice.id }.quantity!!.amount, 0.01, "12 oz left")
    }

    @Test
    fun cansAndEggsStayCounted() {
        val (store, catalog) = setUp()
        store.commit("Beans", Kitchen.addChanges(store, catalog, Purchase("Black beans", foodId = "usda:8", quantity = Quantity(2.0, MeasureUnit.CAN), unitSize = Quantity(15.0, MeasureUnit.OZ)), today))
        store.commit("Eggs", Kitchen.addChanges(store, catalog, Purchase("Eggs", quantity = Quantity(1.0, MeasureUnit.ITEM), unitSize = Quantity(24.0, MeasureUnit.OZ)), today))
        assertEquals(Quantity(2.0, MeasureUnit.CAN), store.inventory().single { it.name == "Black beans" }.quantity)
        assertEquals(Quantity(1.0, MeasureUnit.ITEM), store.inventory().single { it.name == "Eggs" }.quantity)
    }

    @Test
    fun itemsSwitchBetweenPacksAndWeight() {
        val half = InventoryItem("r", "Rice", quantity = Quantity(12.0, MeasureUnit.OZ), unitSize = Quantity(24.0, MeasureUnit.OZ), location = StorageLocation.PANTRY)
        val packs = Kitchen.switched(half)!!
        assertEquals(Quantity(1.0, MeasureUnit.ITEM), packs.quantity)
        assertEquals(StockLevel.OPENED, packs.level, "half a bag is an opened one")
        val two = InventoryItem("r", "Rice", quantity = Quantity(2.0, MeasureUnit.ITEM), unitSize = Quantity(24.0, MeasureUnit.OZ))
        assertEquals(Quantity(48.0, MeasureUnit.OZ), Kitchen.switched(two)!!.quantity)
        assertEquals(null, Kitchen.switched(InventoryItem("m", "Milk", quantity = Quantity(1.0, MeasureUnit.ITEM))), "no pack size, nothing to switch")
    }
}
