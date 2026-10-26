package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.recipe.SubstitutionRating
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.shopping.Store
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChangesTest {
    private val unmatched = Fixtures.bowl.copy(id = "raw", ingredients = Fixtures.bowl.ingredients.map { it.copy(foodId = null, role = Role.FLAVOR) })

    private val seeded: Snapshot = listOf(
        Change.UpsertRecipe(Fixtures.bowl), Change.UpsertRecipe(unmatched), Change.UpsertFood(Fixtures.chicken),
        Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
        Change.UpsertInventoryItem(InventoryItem("i1", "Rice")),
        Change.UpsertPlanEntry(PlanEntry("p1", "2026-10-19", "dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("thomas")))),
        Change.UpsertProduct(Product("chicken", "walmart", "Chicken 2.5 lb", Quantity(2.5, MeasureUnit.LB), sku = "1")),
        Change.RouteFood("gochujang", "hmart"),
        Change.UpsertExtraItem(ExtraItem("x0", "Decaf coffee")),
        Change.SetDislikes(listOf("olives")),
    ).fold(Snapshot()) { s, c -> c.apply(s) }

    @Test
    fun everyChangeIsExactlyReversible() {
        val changes = listOf(
            Change.UpsertRecipe(Fixtures.bowl.copy(title = "Better bowl")), Change.UpsertRecipe(Fixtures.bowl.copy(id = "new")), Change.DeleteRecipe("bowl"),
            Change.UpsertFood(Fixtures.chicken.copy(name = "Chicken thigh")), Change.UpsertFood(Fixtures.rice), Change.DeleteFood("chicken"),
            Change.AddSubstitutionFeedback(SubstitutionFeedback("s1", SubstitutionRating.WORKED, by = "ande")),
            Change.RememberMatch("Chicken breast", "chicken", "Chicken", Role.PROTEIN), Change.SetMatchMemory("x", "y"),
            Change.UpsertPlanEntry(PlanEntry("p2", "2026-10-20", "lunch", MealSource.Skip, listOf(Attendee("thomas")))), Change.DeletePlanEntry("p1"),
            Change.UpsertInventoryItem(InventoryItem("i1", "Rice", quantity = Quantity(500.0, MeasureUnit.G))), Change.DeleteInventoryItem("i1"),
            Change.SetEaten("p1", "thomas", "2026-10-19"),
            Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0)), Change.DeletePerson("thomas"),
            Change.SetSchedule("thomas", Schedule("16_8")),
            Change.UpsertProduct(Product("chicken", "walmart", "Chicken 5 lb", Quantity(5.0, MeasureUnit.LB), sku = "2")), Change.DeleteProduct("chicken", "walmart"),
            Change.RouteFood("gochujang", null), Change.RouteFood("tofu", "hmart"),
            Change.UpsertStore(Store("h-mart", "H Mart")), Change.UpsertStore(Store("walmart", "Walmart Supercenter", "walmart")),
            Change.DeleteStore("walmart"), Change.SetDefaultStore("h-mart"),
            Change.UpsertExtraItem(ExtraItem("x1", "Toilet paper", quantity = Quantity(1.0, MeasureUnit.ITEM))),
            Change.UpsertExtraItem(ExtraItem("x0", "Decaf coffee", keep = true)), Change.DeleteExtraItem("x0"),
            Change.SetDislikes(listOf("olives", "Mushroom")), Change.SetDislikes(emptyList()),
        )
        for (c in changes) {
            val after = c.apply(seeded)
            assertTrue(after != seeded, "${c.describe()} should change something")
            assertEquals(seeded, c.inverse(seeded).fold(after) { s, inv -> inv.apply(s) }, "inverse of ${c.describe()}")
        }
    }

    @Test
    fun rememberMatchFillsEveryUnmatchedLineAndNamesThemAsKeys() {
        val c = Change.RememberMatch("chicken breast", "chicken", "Chicken", Role.PROTEIN)
        assertEquals(setOf("match:chicken breast", "recipe:raw"), c.keys(seeded))
        val after = c.apply(seeded)
        val line = after.library.recipes.first { it.id == "raw" }.ingredients.first()
        assertEquals("chicken", line.foodId)
        assertEquals(Role.PROTEIN, line.role)
        assertEquals("chicken", after.data.ingredientMatches["chicken breast"])
    }

    @Test
    fun storesSyncAndKeepTheirFoods() {
        assertEquals("h-mart", Store.idFor(" H Mart "))
        assertEquals("trader-joe-s", Store.idFor("Trader Joe's"))
        assertEquals("store", Store.idFor("!!"))
        val added = Change.UpsertStore(Store("h-mart", "H Mart")).apply(seeded)
        val removed = Change.DeleteStore("h-mart").apply(added)
        assertEquals(listOf("walmart"), removed.data.household.stores.map { it.id })
        assertEquals("hmart", removed.data.household.routing.byFood["gochujang"], "routing rules are left alone")
        assertEquals("h-mart", Change.SetDefaultStore("h-mart").apply(added).data.household.routing.defaultStoreId)
    }

    @Test
    fun dislikesAreCleanedAndUndoable() {
        val c = Change.SetDislikes(listOf(" Mushroom ", "olives", "mushroom", ""))
        assertEquals(Domain.HOUSEHOLD, c.domain)
        val after = c.apply(seeded)
        assertEquals(listOf("mushroom", "olives"), after.data.household.dislikes)
        assertEquals(setOf("dislikes"), c.keys(seeded))
        assertEquals(listOf("olives"), c.inverse(seeded).fold(after) { s, inv -> inv.apply(s) }.data.household.dislikes)
    }
}
