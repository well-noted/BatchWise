package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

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
        Change.SetRecipeImage("bowl", HASH_A),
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
            Change.SetAttendeeAmounts("p1", "thomas", mapOf("0" to Quantity(200.0, MeasureUnit.G))),
            Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0)), Change.DeletePerson("thomas"),
            Change.SetSchedule("thomas", Schedule("16_8")),
            Change.UpsertProduct(Product("chicken", "walmart", "Chicken 5 lb", Quantity(5.0, MeasureUnit.LB), sku = "2")), Change.DeleteProduct("chicken", "walmart"),
            Change.RouteFood("gochujang", null), Change.RouteFood("tofu", "hmart"),
            Change.UpsertStore(Store("h-mart", "H Mart")), Change.UpsertStore(Store("walmart", "Walmart Supercenter", "walmart")),
            Change.DeleteStore("walmart"), Change.SetDefaultStore("h-mart"),
            Change.UpsertExtraItem(ExtraItem("x1", "Toilet paper", quantity = Quantity(1.0, MeasureUnit.ITEM))),
            Change.UpsertExtraItem(ExtraItem("x0", "Decaf coffee", keep = true)), Change.DeleteExtraItem("x0"),
            Change.SetDislikes(listOf("olives", "Mushroom")), Change.SetDislikes(emptyList()),
            Change.SetRecipeImage("raw", HASH_A), Change.SetRecipeImage("bowl", HASH_B), Change.SetRecipeImage("bowl", null),
            Change.SetRecipePairings("bowl", listOf(DrinkPairing("Barley tea"))), Change.SetRecipePairings("raw", listOf(DrinkPairing("Lager", alcoholic = true)), add = true),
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

    @Test
    fun aRecipePhotoIsAPointerKeyedPerRecipe() {
        val set = Change.SetRecipeImage("raw", HASH_B)
        assertEquals(Domain.RECIPES, set.domain)
        assertEquals(setOf("recipe-image:raw"), set.keys(seeded), "independent of recipe:raw, so a photo and a recipe edit don't conflict")
        val after = set.apply(seeded)
        assertEquals(mapOf("bowl" to HASH_A, "raw" to HASH_B), after.data.recipeImages)
        assertEquals(seeded.library, after.library, "the recipe itself, including imageRef, is untouched")
        assertEquals(seeded, set.inverse(seeded).fold(after) { s, inv -> inv.apply(s) })
        assertEquals(mapOf("raw" to HASH_B), Change.SetRecipeImage("bowl", null).apply(after).data.recipeImages)
        assertEquals(HASH_A, Change.SetRecipeImage("bowl", null).inverse(seeded).single().let { (it as Change.SetRecipeImage).sha256 })
    }

    @Test
    fun aPhotoPointerMustBeALowercaseSha256() {
        for (bad in listOf("", "abc", HASH_A.uppercase(), HASH_A + "0", "g".repeat(64), "../" + HASH_A.drop(3))) {
            assertFailsWith<IllegalArgumentException>(bad) { Change.SetRecipeImage("bowl", bad) }
        }
        val wire = Json { classDiscriminator = "kind" }
        assertFailsWith<IllegalArgumentException> {
            wire.decodeFromString(Change.serializer(), """{"kind":"set_recipe_image","recipeId":"bowl","sha256":"nope"}""")
        }
        val set: Change = Change.SetRecipeImage("bowl", HASH_B)
        assertEquals(set, wire.decodeFromString(Change.serializer(), wire.encodeToString(Change.serializer(), set)))
        assertTrue(wire.encodeToString(Change.serializer(), set).contains(""""kind":"set_recipe_image""""))
    }

    @Test
    fun theSnapshotCarriesPhotoPointers() {
        val wire = Json { classDiscriminator = "kind"; encodeDefaults = true }
        val snap = SyncSnapshot(7, seeded.library, seeded.data)
        val back = wire.decodeFromString(SyncSnapshot.serializer(), wire.encodeToString(SyncSnapshot.serializer(), snap))
        assertEquals(mapOf("bowl" to HASH_A), back.data.recipeImages)
        // A snapshot from before photos existed still decodes, with no pointers.
        val old = wire.decodeFromString(HouseholdData.serializer(), "{}")
        assertEquals(emptyMap(), old.recipeImages)
    }

    private companion object {
        val HASH_A = "a".repeat(64)
        val HASH_B = "0123456789abcdef".repeat(4)
    }
}
