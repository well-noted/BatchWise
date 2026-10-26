package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The plan generator using what's at home. Foods and recipes are invented. */
class PlanAroundInventoryTest {
    private val rice = Food("t:rice", "White rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2), defaultRole = Role.CARB)
    private val tofu = Food("t:tofu", "Tofu, firm", Nutrients(kcal = 144.0, proteinG = 17.0, fatG = 9.0, carbsTotalG = 3.0), defaultRole = Role.PROTEIN)
    private val spinach = Food("t:spinach", "Spinach", Nutrients(kcal = 23.0, proteinG = 2.9, fatG = 0.4, carbsTotalG = 3.6), defaultRole = Role.VEG)
    private val peppers = Food("t:peppers", "Bell peppers", Nutrients(kcal = 26.0, proteinG = 1.0, fatG = 0.3, carbsTotalG = 6.0), defaultRole = Role.VEG)
    private val catalog = MapFoodCatalog(listOf(rice, tofu, spinach, peppers))

    private fun main(id: String, title: String, veg: Food) = Recipe(
        id, title, 2.0,
        listOf(
            RecipeIngredient(tofu.name, tofu.id, 300.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient(rice.name, rice.id, 300.0, MeasureUnit.G, role = Role.CARB),
            RecipeIngredient(veg.name, veg.id, 150.0, MeasureUnit.G, role = Role.VEG),
        ),
        tags = setOf("meal:main"), prepMinutes = 20,
    )

    private val library = listOf(
        main("p1", "Tofu pepper rice", peppers),
        main("p2", "Tofu pepper stir fry", peppers),
        main("s1", "Tofu spinach rice", spinach),
        main("p3", "Pepper tofu bowl", peppers),
    )
    private val household = Household(people = listOf(Person("a", "A", kcalOverride = 2200.0), Person("b", "B", kcalOverride = 1600.0)))
    private val today = "2026-10-25"
    private val days = IsoDates.range("2026-10-26", "2026-10-28")

    private fun generate(req: PlanRequest, pantry: PlanPantry, existing: List<PlanEntry> = emptyList()): GeneratedPlan {
        val byId = library.associateBy { it.id }
        return PlanGenerator.generate(library.map(RecipeCandidate::of), byId::get, catalog, household, emptySet(), existing, emptyList(), req, pantry)
    }

    private fun snapshot(vararg items: InventoryItem, plan: List<PlanEntry> = emptyList()) =
        Snapshot(BatchWiseDocument(recipes = library), HouseholdData(household = household, inventory = items.toList(), plan = plan))

    private val spinachGoingOff = InventoryItem("sp", "Spinach", spinach.id, Quantity(200.0, MeasureUnit.G), location = StorageLocation.FRIDGE, added = "2026-10-22")

    @Test
    fun spinachAboutToGoOffGetsUsedFirst() {
        val req = PlanRequest(days, listOf("dinner"), mapOf("a" to listOf("dinner"), "b" to listOf("dinner")), portionsPerCook = 3, seed = 3)
        val bare = generate(req, PlanPantry())
        val stocked = generate(req, PlanPantry.of(snapshot(spinachGoingOff), catalog, today))
        assertEquals("s1", stocked.chunks.single().recipeId)
        assertEquals(listOf("Spinach"), stocked.chunks.single().usesUp)
        // Without the pantry (or with useInventory off) the seed decides as before.
        assertEquals(bare, generate(req.copy(useInventory = false), PlanPantry.of(snapshot(spinachGoingOff), catalog, today)))
        assertTrue(bare.chunks.single().usesUp.isEmpty())
    }

    @Test
    fun whatsAtHomeCountsOnceAcrossThePlan() {
        // Two chunks: the first takes the spinach, the second gets no credit for it.
        val req = PlanRequest(IsoDates.range("2026-10-26", "2026-10-31"), listOf("dinner"), mapOf("a" to listOf("dinner")), portionsPerCook = 3, seed = 1)
        val plan = generate(req, PlanPantry.of(snapshot(spinachGoingOff), catalog, today))
        assertEquals("s1", plan.chunks.first().recipeId)
        assertTrue(plan.chunks[1].usesUp.isEmpty())
        assertTrue(plan.chunks[1].recipeId != "s1")
    }

    @Test
    fun unplannedLeftoversFillMealsBeforeAnythingIsCooked() {
        val box = InventoryItem("box", "Tofu pepper rice", recipeId = "p1", personId = "a", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-24")
        val req = PlanRequest(days, listOf("lunch"), mapOf("a" to listOf("lunch")), portionsPerCook = 3, seed = 5, useLeftovers = true)
        val plan = generate(req, PlanPantry.of(snapshot(box), catalog, today))
        // Two boxes, two lunches; the third is cooked.
        assertEquals(listOf("2026-10-26", "2026-10-27"), plan.leftovers.map { it.date })
        assertTrue(plan.leftovers.all { it.inventoryItemId == "box" && it.people == listOf("a") })
        assertEquals(listOf("2026-10-28"), plan.chunks.single().days)
        val entries = plan.entries()
        assertEquals(MealSource.Leftover("box"), entries.first { it.date == "2026-10-26" }.source)
        assertTrue(plan.summary().endsWith(", 2 from leftovers"), plan.summary())
        assertTrue(plan.notes.any { it.contains("from leftovers") })

        // Off by default; and boxes already spoken for, or going off before a day, aren't used.
        assertTrue(generate(req.copy(useLeftovers = false), PlanPantry.of(snapshot(box), catalog, today)).leftovers.isEmpty())
        val reserved = PlanEntry("2026-10-26:lunch:a", "2026-10-26", "dinner", MealSource.Leftover("box"), listOf(Attendee("a")))
        assertEquals(1, generate(req, PlanPantry.of(snapshot(box, plan = listOf(reserved)), catalog, today)).leftovers.size)
        val oldBox = box.copy(added = "2026-10-21") // keeps four days: until the 25th
        assertTrue(generate(req, PlanPantry.of(snapshot(oldBox), catalog, today)).leftovers.isEmpty())
        // A box sized for A isn't B's lunch.
        val forB = req.copy(people = mapOf("b" to listOf("lunch")))
        assertTrue(generate(forB, PlanPantry.of(snapshot(box), catalog, today)).leftovers.isEmpty())
        // Saving writes the leftover entries too, in one batch.
        assertEquals(3, plan.changes().count { it is Change.UpsertPlanEntry })
    }
}
