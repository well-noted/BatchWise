package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Calorie balancing over MCP. Everyone and everything in it is invented. */
class BalancingToolsTest {
    private val admin = Principal.admin("x", "x")
    private val oats = Food("food:oats", "Rolled oats", Nutrients(kcal = 380.0, proteinG = 13.0, fatG = 6.5, carbsTotalG = 68.0, fiberG = 10.0), defaultRole = Role.CARB)
    private val porridge = Recipe("porridge", "Test Porridge", 4.0, listOf(RecipeIngredient("Oats", oats.id, 320.0, MeasureUnit.G, role = Role.CARB)))

    /** Yesterday Robin had a big takeaway dinner. */
    private val takeaway = PlanEntry(
        "2026-10-25:dinner:robin", "2026-10-25", "dinner", MealSource.External("Test Takeaway", Nutrients(kcal = 1700.0)), listOf(Attendee("robin")),
    )

    /** Porridge cooked on Saturday, boxed for today's breakfast. */
    private val boxed = PlanEntry("2026-10-26:breakfast:robin", "2026-10-26", "breakfast", MealSource.FromRecipe("porridge"), listOf(Attendee("robin")), cookedOn = "2026-10-24")
    private val box = InventoryItem("leftover-porridge-robin", "Test Porridge", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, recipeId = "porridge", personId = "robin")

    private fun harness() = ToolHarness("2026-10-26T09:00:00").also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("robin", "Robin", kcalOverride = 2100.0)),
                Change.UpsertPerson(Person("kit", "Kit", kcalOverride = 1800.0)),
                Change.UpsertFood(oats), Change.UpsertRecipe(porridge),
                Change.UpsertPlanEntry(takeaway), Change.UpsertPlanEntry(boxed), Change.UpsertInventoryItem(box),
            ))
        }
    }

    @Test
    fun itsOffUntilTurnedOnAndThenLowersTheComingDays() {
        harness().run { call, _, _ ->
            val shown = call("set_balancing", """{"person_id":"robin"}""")
            assertFalse(shown.isError, shown.text)
            val before = shown.obj["balancing"]!!.jsonObject
            assertFalse(before["on"]!!.jsonPrimitive.boolean)
            assertEquals(7, before["spreadDays"]!!.jsonPrimitive.int)
            assertEquals(75, before["lowestPercent"]!!.jsonPrimitive.int)
            assertTrue(before["wouldBe"]!!.jsonPrimitive.content.startsWith("−"), before.toString())
            assertEquals("unchanged", shown.obj["status"]!!.jsonPrimitive.content)

            val on = call("set_balancing", """{"person_id":"robin","on":true,"spread_days":5}""")
            assertFalse(on.isError, on.text)
            val b = on.obj["balancing"]!!.jsonObject
            assertTrue(b["on"]!!.jsonPrimitive.boolean)
            assertEquals(5, b["spreadDays"]!!.jsonPrimitive.int)
            assertTrue(b["todayKcal"]!!.jsonPrimitive.int < b["todayNormalKcal"]!!.jsonPrimitive.int)
            assertTrue(b["ahead"]!!.jsonPrimitive.content.endsWith("a day for 5 days"), b.toString())
            assertEquals("applied", on.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)

            val household = call("get_household", "{}").obj["people"]!!.jsonArray.map { it.jsonObject }
            val robin = household.first { it["id"]!!.jsonPrimitive.content == "robin" }["balancing"]!!.jsonObject
            assertTrue(robin["on"]!!.jsonPrimitive.boolean)
            assertTrue(robin["todayKcal"]!!.jsonPrimitive.double < robin["todayNormalKcal"]!!.jsonPrimitive.double)
            val kit = household.first { it["id"]!!.jsonPrimitive.content == "kit" }["balancing"]!!.jsonObject
            assertFalse(kit["on"]!!.jsonPrimitive.boolean)
            assertNull(kit["todayKcal"])
        }
    }

    @Test
    fun outOfRangeSettingsAreRefused() {
        harness().run { call, _, _ ->
            assertTrue(call("set_balancing", """{"person_id":"robin","spread_days":20}""").isError)
            assertTrue(call("set_balancing", """{"person_id":"robin","lowest_percent":90}""").isError)
            assertTrue(call("set_balancing", """{"person_id":"nobody","on":true}""").isError)
        }
    }

    @Test
    fun getRecipeGivesTheBalancedPortionAndSaysSo() {
        harness().run { call, _, _ ->
            fun portion(reply: ToolHarness.Reply) = reply.obj["portions"]!!.jsonArray.map { it.jsonObject }
            val plain = portion(call("get_recipe", """{"id":"porridge","people":["robin","kit"],"date":"2026-10-26","occasion":"lunch"}"""))
            assertTrue(plain.all { it["balancing"] == null })
            call("set_balancing", """{"person_id":"robin","on":true}""")
            val balanced = portion(call("get_recipe", """{"id":"porridge","people":["robin","kit"],"date":"2026-10-26","occasion":"lunch"}"""))
            val robin = balanced.first { it["personId"]!!.jsonPrimitive.content == "robin" }
            assertTrue(robin["targetKcal"]!!.jsonPrimitive.double < robin["normalTargetKcal"]!!.jsonPrimitive.double)
            assertTrue(robin["kcal"]!!.jsonPrimitive.double < plain.first { it["personId"]!!.jsonPrimitive.content == "robin" }["kcal"]!!.jsonPrimitive.double)
            assertTrue("less" in robin["balancing"]!!.jsonPrimitive.content)
            val kit = balanced.first { it["personId"]!!.jsonPrimitive.content == "kit" }
            assertNull(kit["balancing"], "Kit doesn't balance")
        }
    }

    @Test
    fun eatingFromABoxTakesTheBalancedShareAndLeavesTheRest() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_balancing", """{"person_id":"robin","on":true}""")
            val ate = call("mark_eaten", """{"entry_id":"${boxed.id}"}""")
            assertFalse(ate.isError, ate.text)
        }
        val left = h.service.snapshot.data.inventory.first { it.id == box.id }.quantity!!.amount
        assertTrue(left > 1.0 && left < 1.5, "a smaller serving leaves part of the box: $left")
    }
}
