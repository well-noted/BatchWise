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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Cooking makes containers and eating takes them out. Recipes invented for the test. */
class CookTest {
    private val monday = "2026-10-26"
    private val tuesday = "2026-10-27"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        val stew = Recipe(
            "stew", "Quillon stew", 2.0,
            listOf(
                RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN),
                RecipeIngredient("White rice, cooked", "usda:2", 400.0, MeasureUnit.G, role = Role.CARB),
            ),
        )
        store.commit("Recipe", listOf(Change.UpsertRecipe(stew)))
        store.commit("Stock", listOf(Change.UpsertInventoryItem(InventoryItem("chicken", "Chicken breast", foodId = "usda:1", quantity = Quantity(2000.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = monday))))
        Planning.saveAll(store, listOf(monday, tuesday).map { Planning.entry(it, "dinner", "stew", listOf(Attendee("a"), Attendee("b"))) }, "Stew")
        return store to catalog
    }

    @Test
    fun doneCooksTheMealsTakesIngredientsOutAndBoxesUpLaterDays() {
        val (store, catalog) = setUp()
        val ids = store.planEntries(monday, tuesday).map { it.id }

        val plan = Cook.plan(store, catalog, ids, monday, mapOf("stew" to 1600.0))
        val logId = Cook.commit(store, plan, "Cooked")
        assertNotNull(logId)

        assertTrue(store.planEntries(monday, tuesday).all { it.cookedOn == monday })
        assertTrue(store.inventory().first { it.id == "chicken" }.quantity!!.amount < 2000.0, "the chicken came out")
        // Monday is eaten fresh; Tuesday goes in one container per person, sized from the weighed batch.
        val boxes = store.inventory().filter { it.isLeftover }.associateBy { it.personId }
        assertEquals(setOf("a", "b"), boxes.keys)
        assertTrue(boxes.values.all { it.quantity!!.amount == 1.0 && it.location == StorageLocation.FRIDGE })
        assertTrue(boxes.getValue("a").portionGrams!! > boxes.getValue("b").portionGrams!!, "A eats more, so A's box is heavier")

        // Done twice takes nothing out twice.
        assertTrue(Cook.plan(store, catalog, ids, monday).changes.isEmpty())

        // One undo puts it all back.
        store.undo(logId)
        assertTrue(store.inventory().none { it.isLeftover })
        assertEquals(2000.0, store.inventory().single().quantity!!.amount)
        assertTrue(store.planEntries(monday, tuesday).all { it.cookedOn == null })
    }

    @Test
    fun eatingAMealCookedAheadTakesItsContainerOut() {
        val (store, catalog) = setUp()
        val entries = store.planEntries(monday, tuesday).sortedBy { it.date }
        Cook.commit(store, Cook.plan(store, catalog, entries.map { it.id }, monday), "Cooked")
        val (mon, tue) = entries

        // Eaten fresh on the cook day: no container moves.
        store.setEaten(mon, "a", true)
        assertEquals(2, store.inventory().count { it.isLeftover })

        // Tuesday's is from A's container, the last one, so it goes. The stale entry (not cooked yet) still finds it.
        val id = store.setEaten(tue, "a", true)
        assertNull(store.inventory().firstOrNull { it.isLeftover && it.personId == "a" })
        assertNotNull(store.inventory().firstOrNull { it.isLeftover && it.personId == "b" }, "B's container stays")
        assertTrue((tue.id to "a") in store.eaten(tuesday, tuesday))

        // Undo brings the container back.
        store.undo(id!!)
        assertNotNull(store.inventory().firstOrNull { it.isLeftover && it.personId == "a" })
        assertTrue((tue.id to "a") !in store.eaten(tuesday, tuesday))
    }

    @Test
    fun eatingOneNowMarksTodaysMealOrTakesOneFromTheNewContainer() {
        val (store, catalog) = setUp()
        val entries = store.planEntries(monday, tuesday)
        val mon = entries.first { it.date == monday }
        // Cooked on Sunday: both days go in containers, so A's "eating now" comes out of A's; on Monday B's is today's meal.
        val sunday = Cook.withEatingNow(Cook.plan(store, catalog, entries.map { it.id }, "2026-10-25"), setOf("a"), entries, "2026-10-25", nowMinute = 18 * 60)
        assertEquals(1.0, sunday.leftovers.single { it.personId == "a" }.quantity!!.amount, "two of A's meals were boxed, one is eaten now")

        val plan = Cook.withEatingNow(Cook.plan(store, catalog, entries.map { it.id }, monday), setOf("a", "b"), entries, monday, nowMinute = 18 * 60)
        Cook.commit(store, plan, "Cooked")
        assertEquals(setOf(mon.id to "a", mon.id to "b"), store.eaten(monday, monday))
        assertEquals(2, store.inventory().count { it.isLeftover }, "Tuesday's containers are untouched")
    }

    @Test
    fun cookingAnUnplannedRecipeMakesSharedContainers() {
        val (store, catalog) = setUp()
        val plan = Cook.planUnplanned(store, catalog, store.recipe("stew")!!, monday, eatingNow = 1)
        Cook.commit(store, plan, "Cooked")
        val box = store.inventory().single { it.isLeftover }
        assertNull(box.personId, "anyone's")
        assertEquals(1.0, box.quantity!!.amount, "2 servings, one eaten now")
        assertEquals("1 container in the fridge", Cook.madeText(plan))
    }

    @Test
    fun eatingNowPicksTodaysMealNearestTheTime() {
        val (store, catalog) = setUp()
        Planning.saveAll(store, listOf(Planning.entry(monday, "lunch", "stew", listOf(Attendee("a")))), "Lunch too")
        val entries = store.planEntries(monday, tuesday)
        val lunch = entries.first { it.occasionId == "lunch" }
        val plan = Cook.withEatingNow(Cook.plan(store, catalog, entries.map { it.id }, monday), setOf("a"), entries, monday, nowMinute = 12 * 60 + 30)
        Cook.commit(store, plan, "Cooked")
        assertEquals(setOf(lunch.id to "a"), store.eaten(monday, monday), "eating at half past twelve is lunch, not dinner")
    }
}
