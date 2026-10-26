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
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** thaw_plan over MCP and REST, acted on with move_inventory. Foods and recipes are invented. */
class ThawPlanToolsTest {
    private val admin = Principal.admin("phone", "phone")
    // No nutrition, so the recipe is scaled by servings: 600 g of thighs for one.
    private val thighs = Food("food:thighs", "Chicken thighs, boneless", Nutrients())
    private val traybake = Recipe("traybake", "Test thigh traybake", 1.0, listOf(RecipeIngredient("Chicken thighs", thighs.id, 600.0, MeasureUnit.G)), prepMinutes = 30)

    private fun seeded(scopes: List<String> = listOf("all=direct")): ToolHarness {
        val h = ToolHarness("2026-10-25T12:00:00", scopes)
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertFood(thighs), Change.UpsertRecipe(traybake),
                Change.UpsertPlanEntry(PlanEntry("mon", "2026-10-26", "dinner", MealSource.FromRecipe("traybake"), listOf(Attendee("thomas")))),
                Change.UpsertInventoryItem(InventoryItem("thighs", "Chicken thighs", thighs.id, Quantity(3.0, MeasureUnit.ITEM), StorageLocation.FREEZER, unitSize = Quantity(500.0, MeasureUnit.G), added = "2026-10-01")),
            ))
        }
        return h
    }

    @Test
    fun thePlanSaysWhatToMoveAndMovingItClearsIt() {
        val h = seeded()
        h.run { call, get, _ ->
            val plan = call("thaw_plan", "{}") // today to two days on, at the server's time
            assertTrue(!plan.isError, plan.text)
            assertEquals("2026-10-25", plan.obj["from"]!!.jsonPrimitive.content)
            assertEquals("2026-10-27", plan.obj["to"]!!.jsonPrimitive.content)
            assertEquals("2026-10-25T12:00", plan.obj["now"]!!.jsonPrimitive.content)
            val step = plan.obj["steps"]!!.jsonArray.single().jsonObject
            assertEquals("thighs", step["itemId"]!!.jsonPrimitive.content)
            assertEquals("2026-10-25T20:00", step["moveBy"]!!.jsonPrimitive.content)
            assertEquals("planned", step["status"]!!.jsonPrimitive.content)
            assertEquals(2.0, step["count"]!!.jsonPrimitive.content.toDouble())
            assertEquals("FRIDGE", step["to"]!!.jsonPrimitive.content)

            // Acting on it is an ordinary move.
            val moved = call("move_inventory", """{"id":"thighs","to":"fridge","count":2}""")
            assertTrue(!moved.isError, moved.text)
            assertEquals(1.0, h.service.snapshot.data.inventory.first { it.id == "thighs" }.quantity!!.amount)
            assertTrue(call("thaw_plan", "{}").obj["steps"]!!.jsonArray.isEmpty())

            // REST, at the user's own time: Monday afternoon is too late for the fridge.
            val late = Json.parseToJsonElement(get("/api/thaw-plan?from=2026-10-26&to=2026-10-26&now=2026-10-26T15:00")).jsonObject
            assertTrue(late["steps"]!!.jsonArray.isEmpty()) // already moved
            assertTrue(get("/api/thaw-plan?from=2026-10-26&to=2026-10-20").contains("from must not be after to"))
            assertTrue(get("/api/thaw-plan?now=tonight").contains("expected yyyy-MM-ddTHH:mm"))
        }
    }

    @Test
    fun tooLateOverRestAndScopes() {
        val h = seeded(listOf("inventory=direct"))
        h.run { call, get, _ ->
            val late = Json.parseToJsonElement(get("/api/thaw-plan?from=2026-10-26&to=2026-10-26&now=2026-10-26T15:00")).jsonObject
            val step = late["steps"]!!.jsonArray.single().jsonObject
            assertEquals("too_late", step["status"]!!.jsonPrimitive.content)
            assertTrue(step["quickThaw"]!!.jsonPrimitive.content.contains("cold water"))
            // The plan reads meals, so a token without plan access can't ask for it.
            val denied = call("thaw_plan", "{}")
            assertTrue(denied.isError && denied.text.contains("may not read plan"), denied.text)
        }
    }
}
