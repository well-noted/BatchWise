package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shopping list counts what's in the kitchen, and bought things go back in. Recipes invented for the test. */
class ShoppingInventoryTest {
    private val monday = "2026-10-26"
    private val sunday = "2026-11-01"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        store.commit(
            "Recipe",
            listOf(Change.UpsertRecipe(Recipe("bowl", "Quillon bowl", 2.0, listOf(
                RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
                RecipeIngredient("White rice, cooked", "usda:2", 400.0, MeasureUnit.G, role = Role.CARB),
            )))),
        )
        Planning.saveAll(store, listOf(Planning.entry(monday, "dinner", "bowl", listOf(Attendee("a")))), "Bowl")
        return store to catalog
    }

    private fun line(store: Store, catalog: AppCatalog, foodId: String) =
        RangeList.build(store, catalog, monday, sunday).list.items.firstOrNull { it.foodId == foodId }

    @Test
    fun whatsInTheKitchenComesOffTheListAndRegularsGoOn() {
        val (store, catalog) = setUp()
        assertNotNull(line(store, catalog, "usda:1"), "nothing at home yet")

        store.commit(
            "Kitchen",
            listOf(
                Change.UpsertInventoryItem(InventoryItem("chicken", "Chicken breast", foodId = "usda:1", quantity = Quantity(2000.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = monday)),
                Change.UpsertInventoryItem(InventoryItem("lime", "Limes", level = StockLevel.OUT, quantity = Quantity(0.0, MeasureUnit.ITEM), restock = true, added = monday)),
            ),
        )
        val list = RangeList.build(store, catalog, monday, sunday)
        assertNull(list.list.items.firstOrNull { it.foodId == "usda:1" }, "2 kg of chicken covers it")
        assertNotNull(list.list.items.firstOrNull { it.foodId == "usda:2" }, "the rice still needs buying")
        assertTrue(list.list.items.any { it.name == "Limes" }, "a regular that's out goes on the list")
    }

    @Test
    fun cookedMealsDontAddToTheList() {
        val (store, catalog) = setUp()
        Cook.commit(store, Cook.plan(store, catalog, store.planEntries(monday, monday).map { it.id }, monday), "Cooked")
        assertNull(line(store, catalog, "usda:2"))
    }

    @Test
    fun countsRoundUpForBuying() {
        assertEquals(2.0, RangeList.buyable(Quantity(1.9, MeasureUnit.ITEM)).amount)
        assertEquals(1.0, RangeList.buyable(Quantity(0.3, MeasureUnit.CLOVE)).amount)
        assertEquals(2.0, RangeList.buyable(Quantity(2.0, MeasureUnit.CAN)).amount)
        assertEquals(1.9, RangeList.buyable(Quantity(1.9, MeasureUnit.KG)).amount, "weights stay as they are")
    }

    @Test
    fun puttingAwayTheBoughtRiceTakesItOffTheList() {
        val (store, catalog) = setUp()
        val rice = line(store, catalog, "usda:2")!!
        store.commit("Put away", Kitchen.putAwayChanges(store, catalog, listOf(rice), monday))
        val item = store.inventory().single()
        assertEquals("usda:2", item.foodId)
        assertNull(line(store, catalog, "usda:2"), "what was bought covers the need")
    }
}
