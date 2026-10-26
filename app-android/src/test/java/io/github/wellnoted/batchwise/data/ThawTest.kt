package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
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
import kotlin.test.assertTrue

/** "Take out tonight" from the phone's own store. Recipes invented for the test. */
class ThawTest {
    private val monday = "2026-10-26"
    private val tuesday = "2026-10-27"
    private val morning = "2026-10-26T10:00"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        val stew = Recipe(
            "stew", "Quillon stew", 2.0,
            listOf(RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN)),
        )
        store.commit("Recipe", listOf(Change.UpsertRecipe(stew)))
        return store to catalog
    }

    @Test
    fun aFrozenContainerForTomorrowGoesOutTonightAndMovedClearsIt() {
        val (store, catalog) = setUp()
        Planning.saveAll(store, listOf(monday, tuesday).map { Planning.entry(it, "dinner", "stew", listOf(Attendee("a"), Attendee("b"))) }, "Stew")
        Cook.commit(store, Cook.plan(store, catalog, store.planEntries(monday, tuesday).map { it.id }, monday), "Cooked")
        val box = store.inventory().first { it.isLeftover && it.personId == "a" }
        store.commit("Freeze", listOf(Change.MoveInventory(box.id, StorageLocation.FREEZER, monday)))

        val tonight = Thaw.tonight(Thaw.load(store, catalog, monday, tuesday, morning), monday)
        assertEquals(listOf(box.id), tonight.map { it.itemId })
        assertEquals("leftover", tonight.single().kind)

        // B's phone doesn't show A's container unless it shows everyone's.
        ThisPhone.set(store, "b")
        assertTrue(Thaw.load(store, catalog, monday, tuesday, morning).steps.isEmpty())
        Kitchen.setShowEveryone(store, true)
        assertEquals(1, Thaw.load(store, catalog, monday, tuesday, morning).steps.size)

        store.commit("Moved", listOf(Thaw.moveChange(tonight.single(), monday)))
        assertTrue(Thaw.load(store, catalog, monday, tuesday, morning).steps.isEmpty(), "in the fridge now, nothing left to move")
    }

    @Test
    fun frozenChickenForAMealLaterInTheWeekIsListedForItsEvening() {
        val (store, catalog) = setUp()
        val thursday = "2026-10-29"
        Planning.saveAll(store, listOf(Planning.entry(thursday, "dinner", "stew", listOf(Attendee("a")))), "Stew")
        store.commit(
            "Freezer",
            listOf(Change.UpsertInventoryItem(InventoryItem("chicken", "Chicken breast", foodId = "usda:1", quantity = Quantity(1000.0, MeasureUnit.G), location = StorageLocation.FREEZER, added = monday))),
        )
        val s = Thaw.load(store, catalog, monday, "2026-11-01", morning)
        assertTrue(Thaw.tonight(s, monday).isEmpty())
        val later = Thaw.later(s, monday)
        assertEquals(listOf("chicken"), later.values.flatten().map { it.itemId })
        assertTrue(later.keys.single() < thursday, "it goes in an evening before the meal")
    }
}
