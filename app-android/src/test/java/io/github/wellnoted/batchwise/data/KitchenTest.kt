package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KitchenTest {
    private val today = "2026-10-26"

    private fun box(id: String, person: String?, added: String = today) =
        InventoryItem(id, "Zorblax stew", recipeId = "r-stew", personId = person, quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = added)

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))))
        store.commit(
            "Stock",
            listOf(
                Change.UpsertInventoryItem(box("t1", "thomas")),
                Change.UpsertInventoryItem(box("a1", "ande")),
                Change.UpsertInventoryItem(box("a2", "ande")),
                Change.UpsertInventoryItem(box("s1", null)),
                Change.UpsertInventoryItem(InventoryItem("rice", "Rice", quantity = Quantity(1.0, MeasureUnit.ITEM), added = today)),
                Change.UpsertInventoryItem(InventoryItem("lime", "Limes", level = StockLevel.OUT, quantity = Quantity(0.0, MeasureUnit.ITEM), added = today)),
            ),
        )
        return store to catalog
    }

    @Test
    fun eachPhoneSeesItsOwnAndSharedLeftoversUnlessShowingEveryone() {
        val (store, catalog) = setUp()
        ThisPhone.set(store, "thomas")

        val mine = Kitchen.load(store, catalog, today)
        assertEquals(setOf("t1", "s1"), mine.prepped.map { it.item.id }.toSet())
        assertTrue(mine.others.isEmpty(), "Ande's containers stay off Thomas's phone")
        assertTrue(mine.prepped.first { it.item.id == "s1" }.shared)
        assertEquals(listOf("rice"), mine.byLocation[StorageLocation.PANTRY]!!.map { it.item.id })
        assertEquals(listOf("lime"), mine.out.map { it.item.id })

        Kitchen.setShowEveryone(store, true)
        val all = Kitchen.load(store, catalog, today)
        assertEquals(setOf("t1", "s1"), all.prepped.map { it.item.id }.toSet(), "this phone's own meals come first")
        assertEquals(listOf("Ande"), all.others.map { it.name })
        assertEquals(2, all.others.single().portions)

        // A phone that belongs to no one is the kitchen's: everyone's show.
        ThisPhone.set(store, null)
        Kitchen.setShowEveryone(store, false)
        assertEquals(4, Kitchen.load(store, catalog, today).prepped.size)
    }

    @Test
    fun useSoonLeavesOutOtherPeoplesContainers() {
        val (store, catalog) = setUp()
        store.commit("Old", listOf(Change.UpsertInventoryItem(box("a3", "ande", added = "2026-10-20")), Change.UpsertInventoryItem(box("t2", "thomas", added = "2026-10-20"))))
        ThisPhone.set(store, "thomas")
        Kitchen.setShowEveryone(store, true)
        val soon = Kitchen.load(store, catalog, today).useSoon.map { it.item.id }
        assertTrue("t2" in soon)
        assertTrue("a3" !in soon, "Ande's old container shows in Ande's group, not Thomas's use-soon list")
    }

    @Test
    fun addingByNameJoinsTheSameItemInsteadOfDuplicating() {
        val (store, catalog) = setUp()
        store.commit("Add", Kitchen.addChanges(store, catalog, Purchase("Rice", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.PANTRY), today))
        val rice = store.inventory().filter { it.name == "Rice" }
        assertEquals(1, rice.size)
        assertEquals(3.0, rice.single().quantity!!.amount)
    }

    private fun stocked(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit(
            "Stock",
            listOf(
                Change.UpsertInventoryItem(InventoryItem("milk", "Milk", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = today, expires = "2026-10-27")),
                Change.UpsertInventoryItem(InventoryItem("rice", "Rice", quantity = Quantity(1.0, MeasureUnit.ITEM), added = today)),
                Change.UpsertInventoryItem(InventoryItem("beans", "Black beans", quantity = Quantity(2.0, MeasureUnit.ITEM), added = today)),
                Change.UpsertInventoryItem(InventoryItem("gin", "Gin", level = StockLevel.OUT, quantity = Quantity(0.0, MeasureUnit.ITEM), added = today)),
            ),
        )
        store.commit("Gin is a drink", listOf(Change.SetItemCategory(itemId = "gin", category = "ALCOHOL"), Change.SetItemCategory(itemId = "rice", category = "ASIAN")))
        return store to catalog
    }

    @Test
    fun filteredKeepsOnlyTheCategoryAndRecomputesUseSoon() {
        val (store, catalog) = stocked()
        ThisPhone.set(store, null)
        val all = Kitchen.load(store, catalog, today)
        assertEquals(listOf("milk"), all.useSoon.map { it.item.id })

        val asian = all.filtered("ASIAN")
        assertEquals(listOf("rice"), asian.allRows.map { it.item.id })
        assertTrue(asian.useSoon.isEmpty(), "milk is not Asian, so nothing is use-soon in the filter")
        assertTrue(asian.out.isEmpty())
        assertEquals(listOf("gin"), all.filtered("ALCOHOL").out.map { it.item.id })
        assertTrue(all.filtered("LATIN").isEmpty, "a category with nothing in it empties every section")
        assertEquals(all, all.filtered(null))
    }

    @Test
    fun filteredDropsOthersGroupsThatEmptyOut() {
        val (store, catalog) = setUp()
        ThisPhone.set(store, "thomas")
        Kitchen.setShowEveryone(store, true)
        val v = Kitchen.load(store, catalog, today)
        assertEquals(listOf("Ande"), v.others.map { it.name })
        val cat = v.others.single().rows.first().category.id
        assertEquals(listOf("Ande"), v.filtered(cat).others.map { it.name })
        assertTrue(v.filtered("LATIN").others.isEmpty())
    }

    @Test
    fun chipsCountEachItemOnceInTheHouseholdsOrderAndSkipHiddenOnes() {
        val (store, catalog) = stocked()
        ThisPhone.set(store, null)
        val chips = Kitchen.load(store, catalog, today).chips()
        assertEquals(listOf("DAIRY_EGGS", "ALCOHOL", "ASIAN"), chips.map { it.id }.filter { it in setOf("DAIRY_EGGS", "ALCOHOL", "ASIAN") })
        assertTrue(chips.all { it.count > 0 })
        assertEquals(4, chips.sumOf { it.count }, "four items, none counted twice (milk is also use-soon)")

        store.commit("Hide", listOf(Change.UpsertStoreCategory(io.github.wellnoted.batchwise.core.household.StoreCategoryDef("ALCOHOL", "Alcohol", "🍷", hidden = true))))
        assertTrue(Kitchen.load(store, catalog, today).chips().none { it.id == "ALCOHOL" })
    }

    @Test
    fun aHouseholdCategoryCanBeAddedAndPickedFromTheItemSheet() {
        val (store, catalog) = stocked()
        ThisPhone.set(store, null)
        val before = Kitchen.load(store, catalog, today)
        assertEquals("override", before.allRows.first { it.item.id == "rice" }.category.source)

        val changes = Kitchen.addCategoryChanges((store.household() ?: io.github.wellnoted.batchwise.core.household.Household()), "beans", "Bulk bins", "🫘")
        store.commit("Add category", changes)
        val after = Kitchen.load(store, catalog, today)
        val beans = after.allRows.first { it.item.id == "beans" }
        assertEquals("Bulk bins", after.categories.first { it.id == beans.category.id }.name)
        assertEquals(listOf("beans"), after.filtered(beans.category.id).allRows.map { it.item.id })
        assertTrue(after.categories.indexOfFirst { it.id == beans.category.id } < after.categories.indexOfFirst { it.id == "OTHER" }, "new categories go before Other")

        store.commit("Automatic", listOf(Kitchen.setCategory("beans", null)))
        assertTrue(Kitchen.load(store, catalog, today).allRows.first { it.item.id == "beans" }.category.source != "override", "Automatic puts the rules back")
        assertFailsWith<IllegalArgumentException> { Kitchen.addCategoryChanges((store.household() ?: io.github.wellnoted.batchwise.core.household.Household()), "beans", "produce", "🥬") }
    }
}
