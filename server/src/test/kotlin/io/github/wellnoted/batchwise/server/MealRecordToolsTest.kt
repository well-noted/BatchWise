package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** export_meal_record over MCP. Everyone and everything in it is invented. */
class MealRecordToolsTest {
    private val admin = Principal.admin("x", "x")
    private val oats = Food("food:oats", "Rolled oats", Nutrients(kcal = 380.0, proteinG = 13.0, fatG = 6.5, carbsTotalG = 68.0, fiberG = 10.0), defaultRole = Role.CARB)
    private val porridge = Recipe("porridge", "Test Porridge", 2.0, listOf(RecipeIngredient("Oats", oats.id, 160.0, MeasureUnit.G, role = Role.CARB)))
    private val breakfast = PlanEntry.ofRecipe("2026-10-25", "breakfast", "porridge", listOf(Attendee("robin", servings = 2.0)))
    private val lunch = PlanEntry("2026-10-25:lunch:robin", "2026-10-25", "lunch", MealSource.FromRecipe("porridge"), listOf(Attendee("robin")))
    private val beer = PlannedDrink("2026-10-25:dinner:drink:beer", "2026-10-25", "dinner", DrinkPairing("Test Lager", alcoholic = true, servingMl = 355.0, abv = 4.5, kcal = 150.0), listOf("robin"))

    private fun harness() = ToolHarness("2026-10-26T09:00:00").also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("robin", "Robin", kcalOverride = 2100.0)),
                Change.UpsertFood(oats), Change.UpsertRecipe(porridge),
                Change.UpsertPlanEntry(breakfast), Change.UpsertPlanEntry(lunch),
                Change.SetEaten(breakfast.id, "robin", breakfast.date),
                Change.UpsertPlannedDrink(beer), Change.SetDrinkCount(beer.id, "robin", 1.0),
            ))
        }
    }

    @Test
    fun itReturnsTheEatenMealsAndDrinksAsAVersionedRecord() {
        harness().run { call, _, _ ->
            val reply = call("export_meal_record", """{"person_id":"robin","from":"2026-10-24","to":"2026-10-26"}""")
            assertFalse(reply.isError, reply.text)
            val record = MealRecords.fromJson(reply.text)
            assertEquals(1, record.version)
            assertEquals("2026-10-26T09:00:00Z", record.generatedAt)
            assertEquals(3, record.days.size)
            val items = record.days.flatMap { it.items }
            assertEquals(listOf("Test Porridge", "Test Lager"), items.map { it.name })
            assertEquals(2.0, items[0].quantity.value)
            assertEquals(1, record.leftOut.plannedMealsNotEaten, "lunch was only planned")
            assertTrue(record.days[1].totals.alcohol!!.value > 0)
        }
    }

    @Test
    fun itCanGiveCsvAndRefusesSomeoneWhoIsntThere() {
        harness().run { call, _, _ ->
            val csv = call("export_meal_record", """{"person_id":"robin","from":"2026-10-25","format":"csv"}""")
            assertFalse(csv.isError, csv.text)
            val rows = csv.obj["csv"]!!.jsonPrimitive.content.trimEnd().split("\r\n")
            assertEquals(3, rows.size)
            assertTrue(rows[1].startsWith("2026-10-25,breakfast,meal,Test Porridge,recipe,marked_eaten,2,servings,"))
            val nobody = call("export_meal_record", """{"person_id":"nobody","from":"2026-10-25"}""")
            assertTrue(nobody.isError)
        }
    }
}
