package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Choosing recipes on the shopping overview: amounts come only from the recipes included. */
class ShoppingSelectionTest {
    private val mon = "2026-10-19"
    private val sun = "2026-10-25"

    /** A chili and a soup that both use beans, each planned once for two people (four servings planned, as written). */
    private fun plannedPair(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2000.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1600.0))))
        val chili = Recipe("chili", "Test chili", 2.0, listOf(RecipeIngredient("Mystery beans", null, 300.0, MeasureUnit.G), RecipeIngredient("Test peppers", null, 2.0, MeasureUnit.ITEM)))
        val soup = Recipe("soup", "Test soup", 2.0, listOf(RecipeIngredient("Mystery beans", null, 100.0, MeasureUnit.G), RecipeIngredient("Test leeks", null, 1.0, MeasureUnit.ITEM)))
        store.commit("Recipes", listOf(Change.UpsertRecipe(chili), Change.UpsertRecipe(soup)))
        Planning.saveAll(store, listOf(Planning.entry("2026-10-20", "dinner", "chili", listOf(Attendee("a"), Attendee("b")))), "Chili")
        Planning.saveAll(store, listOf(Planning.entry("2026-10-21", "dinner", "soup", listOf(Attendee("a"), Attendee("b")))), "Soup")
        return store to catalog
    }

    private fun RangeList.beans() = list.items.single { it.name.contains("beans", ignoreCase = true) }.needed!!.amount

    @Test
    fun oneRecipeGetsOnlyItsOwnAmountOfASharedIngredient() {
        val (store, catalog) = plannedPair()
        assertEquals(400.0, RangeList.build(store, catalog, mon, sun).beans(), 0.01)

        val chili = RangeList.build(store, catalog, mon, sun, setOf("chili"))
        assertEquals(300.0, chili.beans(), 0.01)
        assertTrue(chili.list.items.none { it.name.contains("leeks", ignoreCase = true) })
        assertEquals(setOf("chili"), chili.selected)
        // The overview still lists every planned recipe.
        assertEquals(listOf("chili", "soup"), chili.recipes.map { it.id })

        assertEquals(100.0, RangeList.build(store, catalog, mon, sun, setOf("soup")).beans(), 0.01)
        assertEquals(400.0, RangeList.build(store, catalog, mon, sun, setOf("chili", "soup")).beans(), 0.01)
    }

    @Test
    fun handAddedItemsStayWhateverRecipesAreSelected() {
        val (store, catalog) = plannedPair()
        Extras.add(store, catalog, listOf(ExtraItem(Extras.newId(), "Decaf coffee")))

        val chili = RangeList.build(store, catalog, mon, sun, setOf("chili"))
        assertTrue(chili.list.items.any { it.name == "Decaf coffee" })
        assertEquals(1, chili.extrasCount)
        // With no recipe at all on the list (a recipe no longer planned), the extra is still there.
        val none = RangeList.build(store, catalog, mon, sun, setOf("gone"))
        assertEquals(listOf("Decaf coffee"), none.list.items.map { it.name })
    }

    @Test
    fun viewAllRestoresTheTotals() {
        val (store, catalog) = plannedPair()
        var selected = RangeList.toggle(emptySet(), "chili")
        assertEquals(setOf("chili"), selected)
        selected = RangeList.toggle(selected, "soup")
        assertEquals(setOf("chili", "soup"), selected)
        selected = RangeList.toggle(selected, "chili")
        assertEquals(setOf("soup"), selected)
        assertEquals(100.0, RangeList.build(store, catalog, mon, sun, selected).beans(), 0.01)

        // "View all ingredients" clears the selection: an empty set is the whole range again.
        val all = RangeList.build(store, catalog, mon, sun, emptySet())
        assertNull(all.selected)
        assertEquals(400.0, all.beans(), 0.01)
        assertEquals(RangeList.build(store, catalog, mon, sun).list.items.map { it.key to it.needed }, all.list.items.map { it.key to it.needed })
    }

    @Test
    fun checkoffsAreKeptAcrossSelections() {
        val (store, catalog) = plannedPair()
        val full = RangeList.build(store, catalog, mon, sun)
        val beans = full.list.items.single { it.name.contains("beans", ignoreCase = true) }
        store.setChecked(full.key, beans.key, true)
        val chili = RangeList.build(store, catalog, mon, sun, setOf("chili"))
        assertEquals(full.key, chili.key)
        assertTrue(chili.list.items.single { it.name.contains("beans", ignoreCase = true) }.key in store.checkedItems(chili.key))
    }

    @Test
    fun recipesWithoutNutritionAreNamedForTheReviewLineNotListedAsProblems() {
        val (store, catalog) = plannedPair()
        val l = RangeList.build(store, catalog, mon, sun)
        assertEquals(listOf("Test chili", "Test soup"), l.needsLinks.sorted())
        assertTrue(l.planProblems.isEmpty(), l.planProblems.toString())
    }
}
