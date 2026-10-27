package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The phone's wiring around core's generator (core tests the picking itself):
 * this device's library goes in, the plan saves and undoes as one batch, the
 * wizard remembers its answers, and dislikes are synced household data.
 * Recipes are invented.
 */
class PlanGeneratorTest {
    private fun setup(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        val chicken = RecipeIngredient("Chicken breast", "usda:1", 300.0, MeasureUnit.G, role = Role.PROTEIN)
        val rice = RecipeIngredient("White rice, cooked", "usda:2", 300.0, MeasureUnit.G, role = Role.CARB)
        store.commit("Recipes", listOf(
            Recipe("m1", "Chicken rice", 2.0, listOf(chicken, rice), tags = setOf("meal:main")),
            Recipe("m2", "Mushroom chicken", 2.0, listOf(chicken, rice, RecipeIngredient("Mushroom", null, 100.0, MeasureUnit.G)), tags = setOf("meal:main")),
        ).map { Change.UpsertRecipe(it) })
        return store to catalog
    }

    @Test
    fun aPlanSavesAndUndoesAsOneBatchAndTheWizardRemembersIt() {
        val (store, catalog) = setup()
        val req = PlanRequest(listOf("2026-10-27", "2026-10-26"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 2, seed = 7)
        val plan = PlanGenerator.generate(store, catalog, req)
        assertEquals(1, plan.chunks.size)
        assertEquals(listOf("2026-10-26", "2026-10-27"), plan.chunks.single().days)
        assertEquals(req, PlanGenerator.lastRequest(store))

        val undo = PlanGenerator.save(store, plan)!!
        assertEquals(2, store.planEntries("2026-10-26", "2026-10-27").size)
        assertTrue(store.recentChanges(1).single().summary.startsWith("Create plan: 1 recipe"))
        store.undo(undo)
        assertTrue(store.planEntries("2026-10-26", "2026-10-27").isEmpty())

        assertNull(PlanGenerator.save(store, plan.copy(chunks = emptyList())))
        assertEquals(listOf("Pick at least one day."), PlanGenerator.generate(store, catalog, req.copy(days = emptyList())).notes)
    }

    @Test
    fun dislikesAreHouseholdDataAndOldPhoneOnesMoveOver() {
        val (store, catalog) = setup()
        // Another phone already synced one word; this phone's old build kept two of its own.
        store.commit("Synced", listOf(Change.SetDislikes(listOf("olives"))))
        store.setMeta("plan_dislikes", """["Mushroom","olives"]""")
        PlanGenerator.migrateLocalDislikes(store)
        assertEquals(listOf("olives", "mushroom"), PlanGenerator.dislikes(store))
        assertEquals("", store.meta("plan_dislikes"))
        val logged = store.recentChanges(50).size
        PlanGenerator.migrateLocalDislikes(store) // a second run does nothing
        assertEquals(logged, store.recentChanges(50).size)
        assertNull(PlanGenerator.setDislikes(store, listOf(" Olives", "mushroom")), "unchanged words log nothing")

        // The generator reads them from the household: the mushroom dish is left out.
        val plan = PlanGenerator.generate(store, catalog, PlanRequest(listOf("2026-10-26"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 1))
        assertEquals("m1", plan.chunks.single().recipeId)
    }

    @Test
    fun whatGoesOffSoonPicksTheRecipeThatUsesIt() {
        val (store, catalog) = setup()
        store.commit("Beans", listOf(Change.UpsertRecipe(Recipe("m3", "Bean rice", 2.0, listOf(
            RecipeIngredient("Black beans", "usda:8", 300.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("White rice, cooked", "usda:2", 300.0, MeasureUnit.G, role = Role.CARB),
        ), tags = setOf("meal:main")))))
        store.commit("Kitchen", listOf(Change.UpsertInventoryItem(InventoryItem(
            "beans", "Black beans", foodId = "usda:8", quantity = Quantity(1.0, MeasureUnit.CAN), location = StorageLocation.FRIDGE,
            level = StockLevel.OPENED, opened = "2026-10-24", added = "2026-10-20", expires = "2026-10-27",
        ))))
        val req = PlanRequest(listOf("2026-10-27"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 1, seed = 3)
        val chunk = PlanGenerator.generate(store, catalog, req, today = "2026-10-26").chunks.single()
        assertEquals("m3", chunk.recipeId)
        assertEquals(listOf("Black beans"), chunk.usesUp)
        // Without the kitchen it's just a pick among equals.
        assertTrue(PlanGenerator.generate(store, catalog, req.copy(useInventory = false), today = "2026-10-26").chunks.single().usesUp.isEmpty())
    }

    @Test
    fun aPlanOfOnlyLeftoversStillSaves() {
        val (store, catalog) = setup()
        store.commit("Box", listOf(Change.UpsertInventoryItem(InventoryItem(
            "box", "Chicken rice", recipeId = "m1", personId = "a", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-25",
        ))))
        val req = PlanRequest(listOf("2026-10-26", "2026-10-27"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 2, seed = 1, useLeftovers = true)
        val plan = PlanGenerator.generate(store, catalog, req, today = "2026-10-26")
        assertTrue(plan.leftovers.isNotEmpty(), plan.toString())
        val onlyLeftovers = plan.copy(chunks = emptyList())
        assertTrue(PlanGenerator.save(store, onlyLeftovers) != null, "entries(), not chunks, decide whether there's anything to save")
        assertEquals(plan.leftovers.size, store.planEntries("2026-10-26", "2026-10-27").size)
    }
}
