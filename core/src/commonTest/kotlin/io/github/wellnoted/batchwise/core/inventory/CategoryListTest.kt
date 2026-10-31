package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StoreCategoryDef
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class CategoryListTest {
    private val json = Json { ignoreUnknownKeys = true; classDiscriminator = "kind" }
    private val baby = StoreCategoryDef("cat-baby", "Baby", "🍼")
    private val pet = StoreCategoryDef("cat-pet", "Pet", "🐕")

    private val formula = InventoryItem("i1", "Formula", foodId = "formula")
    private val gin = InventoryItem("i2", "Gin")
    private val base = Snapshot(data = HouseholdData(inventory = listOf(formula, gin)))

    private fun Snapshot.apply(vararg changes: Change) = changes.fold(this) { acc, c -> c.apply(acc) }
    private fun Snapshot.ids() = CategoryList.list(data.household).map { it.id }

    @Test
    fun aHouseholdWithNoChangesHasTheBuiltInEighteenInOrder() {
        val list = CategoryList.list(Household())
        assertEquals(StoreCategory.entries.map { it.id }, list.map { it.id })
        assertEquals(StoreCategory.entries.map { it.label }, list.map { it.name })
        assertTrue(list.all { it.builtIn && !it.hidden })
    }

    @Test
    fun theFirstAddWritesTheBuiltInsOutAndPlacesTheNewOneWhereAsked() {
        val last = base.apply(Change.UpsertStoreCategory(baby))
        assertEquals(StoreCategory.entries.map { it.id } + "cat-baby", last.ids())
        val beforeOther = base.apply(Change.UpsertStoreCategory(baby, position = StoreCategory.entries.size - 1))
        assertEquals(beforeOther.ids().indexOf("cat-baby") + 1, beforeOther.ids().indexOf("OTHER"))
        val first = base.apply(Change.UpsertStoreCategory(pet, position = 0))
        assertEquals("cat-pet", first.ids().first())
        // Two phones making the same first change independently arrive at the same list.
        assertEquals(last.data.household.storeCategories, last.apply(Change.UpsertStoreCategory(baby)).data.household.storeCategories)
    }

    @Test
    fun builtInsCanBeRenamedHiddenAndReorderedButNeverDeleted() {
        val renamed = base.apply(Change.UpsertStoreCategory(StoreCategoryDef("ASIAN", "East Asian", "🍜")), Change.UpsertStoreCategory(StoreCategoryDef("LATIN", "Mexican and Latin", "🌮", hidden = true)))
        assertEquals("East Asian", CategoryList.byId(renamed.data.household, "ASIAN")!!.name)
        assertTrue(CategoryList.byId(renamed.data.household, "LATIN")!!.hidden)
        assertEquals(StoreCategory.entries.map { it.id }, renamed.ids(), "renaming doesn't move it")
        val moved = renamed.apply(Change.UpsertStoreCategory(StoreCategoryDef("ALCOHOL", "Alcohol", "🍷"), position = 0))
        assertEquals("ALCOHOL", moved.ids().first())
        assertEquals(StoreCategory.entries.size, moved.ids().size)
        val deleted = moved.apply(Change.DeleteStoreCategory("PRODUCE"))
        assertEquals(moved.ids(), deleted.ids(), "a built-in stays")
    }

    @Test
    fun aMissingBuiltInIsAppendedSoNoneGoesMissing() {
        val h = Household(storeCategories = listOf(baby))
        assertEquals(listOf("cat-baby") + StoreCategory.entries.map { it.id }, CategoryList.list(h).map { it.id })
    }

    @Test
    fun resolveByIdOrNameIgnoringCaseAndListsTheValidOnesOtherwise() {
        val all = CategoryList.DEFAULTS + baby
        assertEquals("cat-baby", CategoryList.resolve(all, "cat-baby").id)
        assertEquals("cat-baby", CategoryList.resolve(all, " BABY ").id)
        assertEquals("DAIRY_EGGS", CategoryList.resolve(all, "dairy and eggs").id)
        assertEquals("DAIRY_EGGS", CategoryList.resolve(all, "dairy_eggs").id)
        val e = assertFailsWith<IllegalArgumentException> { CategoryList.resolve(all, "nope") }
        assertTrue(e.message!!.contains("no category 'nope'") && e.message!!.contains("cat-baby (Baby)"), e.message)
        assertFailsWith<IllegalArgumentException> { CategoryList.requireName(all, "baby") }
        assertFailsWith<IllegalArgumentException> { CategoryList.requireName(all, "  ") }
        assertEquals("Baby", CategoryList.requireName(all, "Baby", except = "cat-baby"))
        assertEquals("cat-baby-2", CategoryList.newId(all, "Baby"))
        assertEquals("cat-pet-food", CategoryList.newId(all, "Pet food!"))
        assertEquals("cat-category", CategoryList.newId(all, "!!!"))
    }

    @Test
    fun anItemCanBeMovedIntoACategoryTheHouseholdMadeAndRulesStillShowWhereItWouldHaveBeen() {
        val s = base.apply(Change.UpsertStoreCategory(baby), Change.SetItemCategory(itemId = "i1", category = "cat-baby"))
        val h = s.data.household
        val r = StoreCategories.classify(formula, null, null, overrides = s.data.itemCategories, customIds = CategoryList.customIds(h))
        assertEquals("cat-baby", r.id)
        assertEquals("override", r.source)
        assertEquals(StoreCategory.OTHER, r.category, "where the rules alone put it")
        assertEquals("Baby", CategoryList.display(s, r).name)
        // Moving built-in to built-in is the same as before.
        val g = StoreCategories.classify(gin, null, null, overrides = mapOf("item:i2" to "SNACKS"), customIds = CategoryList.customIds(h))
        assertEquals(StoreCategoryResult(StoreCategory.SNACKS, "override"), g)
        // A food-wide move reaches every container; an item's own beats it.
        val byFood = StoreCategories.classify(formula, null, null, overrides = mapOf("food:formula" to "cat-baby"), customIds = setOf("cat-baby"))
        assertEquals("cat-baby", byFood.id)
        val own = StoreCategories.classify(formula, null, null, overrides = mapOf("food:formula" to "cat-baby", "item:i1" to "PANTRY"), customIds = setOf("cat-baby"))
        assertEquals("PANTRY", own.id)
        // An id for a category that is not defined is ignored.
        assertEquals("default", StoreCategories.classify(formula, null, null, overrides = mapOf("item:i1" to "cat-gone")).source)
        assertEquals("cat-baby", StoreCategories.classify(formula, null, null, overrides = mapOf("item:i1" to "cat-baby"), customIds = setOf("cat-baby")).id)
    }

    @Test
    fun removingACategoryMovesWhatWasInItAndNeverDeletesItems() {
        val s = base.apply(
            Change.UpsertStoreCategory(baby), Change.UpsertStoreCategory(pet),
            Change.SetItemCategory(itemId = "i1", category = "cat-baby"), Change.SetItemCategory(foodId = "formula", category = "cat-baby"),
            Change.SetItemCategory(itemId = "i2", category = "cat-pet"),
        )
        // Home again: the overrides go, so the rules decide.
        val changes = CategoryList.removal(s, CategoryList.byId(s.data.household, "cat-baby")!!, null)
        assertEquals(listOf(Change.SetItemCategory(foodId = "formula", category = null), Change.SetItemCategory(itemId = "i1", category = null), Change.DeleteStoreCategory("cat-baby")), changes)
        val after = s.apply(*changes.toTypedArray())
        assertFalse("cat-baby" in after.ids())
        assertEquals(mapOf("item:i2" to "cat-pet"), after.data.itemCategories)
        assertEquals(s.data.inventory, after.data.inventory)
        // Or on to another category.
        val moved = s.apply(*CategoryList.removal(s, CategoryList.byId(s.data.household, "cat-baby")!!, CategoryList.byId(s.data.household, "cat-pet")).toTypedArray())
        assertEquals(mapOf("item:i1" to "cat-pet", "food:formula" to "cat-pet", "item:i2" to "cat-pet"), moved.data.itemCategories)
        // Built-ins and self-moves are refused.
        val e = assertFailsWith<IllegalArgumentException> { CategoryList.removal(s, CategoryList.byId(s.data.household, "ASIAN")!!, null) }
        assertTrue(e.message!!.contains("built in"), e.message)
        assertFailsWith<IllegalArgumentException> { CategoryList.removal(s, baby, baby) }
    }

    @Test
    fun everyChangeUndoesExactly() {
        val add = Change.UpsertStoreCategory(baby)
        val a1 = add.apply(base)
        assertEquals(base, add.inverse(base).fold(a1) { s, inv -> inv.apply(s) })
        val rename = Change.UpsertStoreCategory(baby.copy(name = "Babies"), position = 0)
        val a2 = rename.apply(a1)
        assertEquals(a1, rename.inverse(a1).fold(a2) { s, inv -> inv.apply(s) })
        val del = Change.DeleteStoreCategory("cat-baby")
        val a3 = del.apply(a2)
        assertEquals(a2, del.inverse(a2).fold(a3) { s, inv -> inv.apply(s) })
        assertEquals(setOf("store-category:cat-baby"), add.keys(base))
        assertEquals(setOf("store-category:cat-baby"), del.keys(base))
    }

    @Test
    fun theChangesRoundTripOnTheWireAndOldSnapshotsAreUntouched() {
        for (c in listOf<Change>(Change.UpsertStoreCategory(baby, 3), Change.DeleteStoreCategory("cat-baby"), Change.SetStoreCategories(listOf(baby, pet)), Change.SetItemCategory(itemId = "i1", category = "cat-baby"))) {
            val text = json.encodeToString(Change.serializer(), c)
            assertEquals(c, json.decodeFromString(Change.serializer(), text))
        }
        assertTrue(json.encodeToString(Change.serializer(), Change.UpsertStoreCategory(baby)).contains(""""kind":"upsert_store_category""""))
        // No categories of its own: the field isn't written at all, so an older reader sees exactly what it did before.
        val plain = Json { classDiscriminator = "kind"; encodeDefaults = true }
        assertFalse(plain.encodeToString(Household.serializer(), Household()).contains("storeCategories"))
        val with = Change.UpsertStoreCategory(baby).apply(base).data.household
        assertEquals(with.storeCategories, plain.decodeFromString(Household.serializer(), plain.encodeToString(Household.serializer(), with)).storeCategories)
        assertEquals(emptyList(), plain.decodeFromString(Household.serializer(), "{}").storeCategories)
        assertNull(runCatching { StoreCategoryDef("whatever", "x", "y") }.getOrNull(), "an id is a built-in name or cat-...")
    }
}
