package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What people actually had: set_portion over MCP, and recorded amounts in get_recipe. Recipes are invented. */
class PortionToolsTest {
    private val admin = Principal.admin("x", "x")
    private val egg = Food("food:egg", "Egg", Nutrients(kcal = 143.0, proteinG = 12.6, fatG = 9.5, carbsTotalG = 0.7), unitWeightsG = mapOf("item" to 50.0), defaultRole = Role.PROTEIN)
    private val toast = Food("food:toast", "Toast", Nutrients(kcal = 265.0, proteinG = 9.0, fatG = 3.2, carbsTotalG = 49.0), unitWeightsG = mapOf("slice" to 30.0), defaultRole = Role.CARB)
    private val breakfast = Recipe(
        "eggs-toast", "Test Eggs on Toast", 2.0,
        listOf(
            RecipeIngredient("Eggs", egg.id, 6.0, MeasureUnit.ITEM, role = Role.PROTEIN),
            RecipeIngredient("Toast", toast.id, 4.0, MeasureUnit.SLICE, role = Role.CARB),
        ),
    )
    private val entry = PlanEntry("b1", "2026-10-26", "breakfast", MealSource.FromRecipe(breakfast.id), listOf(Attendee("thomas"), Attendee("ande")))

    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-10-26T08:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1600.0)),
                Change.UpsertFood(egg), Change.UpsertFood(toast), Change.UpsertRecipe(breakfast), Change.UpsertPlanEntry(entry),
            ))
        }
    }

    private fun JsonObject.line(i: Int) = this["lines"]!!.jsonArray[i].jsonObject
    private fun JsonObject.num(k: String) = this[k]!!.jsonPrimitive.double

    @Test
    fun oneMoreEggIsRecordedAndCountedWithTheToastUnchanged() {
        val h = harness()
        h.run { call, _, _ ->
            val planned = call("get_recipe", """{"id":"eggs-toast","people":["thomas"],"occasion":"breakfast","date":"2026-10-26"}""").obj["portions"]!!.jsonArray[0].jsonObject
            val eggs = planned.line(0)
            assertEquals("Eggs", eggs["name"]!!.jsonPrimitive.content)
            assertEquals("ITEM", eggs["unit"]!!.jsonPrimitive.content)
            val solved = eggs.num("amount")

            val reply = call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[{"ingredient":"eggs","quantity":${solved + 1},"unit":"item"}]}""")
            assertFalse(reply.isError, reply.text)
            assertEquals("applied", reply.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)
            val now = reply.obj["portion"]!!.jsonObject
            assertEquals(planned.num("kcal") + 71.5, now.num("kcal"), 1e-6)
            assertEquals(solved + 1, now.line(0).num("amount"))
            assertTrue(now.line(0)["recorded"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(planned.line(1), now.line(1))

            val stored = h.service.snapshot.data.plan.single()
            assertEquals(mapOf("0" to Quantity(solved + 1, MeasureUnit.ITEM)), stored.attendees.first { it.personId == "thomas" }.amounts)
            assertEquals(emptyMap(), stored.attendees.first { it.personId == "ande" }.amounts)
        }
    }

    /** The bug: after an override, get_recipe people= said the unadjusted amounts while set_portion and the calories said the adjusted ones. */
    @Test
    fun getRecipeShowsWhatSetPortionRecordedAndMatchesItsCalories() {
        val h = harness()
        h.run { call, _, _ ->
            val asked = """{"id":"eggs-toast","people":["thomas"],"occasion":"breakfast","date":"2026-10-26"}"""
            val planned = call("get_recipe", asked).obj["portions"]!!.jsonArray[0].jsonObject
            assertTrue(planned.line(0).num("amount") > 3.0 && planned.line(1).num("amount") > 3.0, "needs more than 3 to lower: $planned")
            val reply = call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[{"ingredient":"eggs","quantity":3,"unit":"item"},{"ingredient":"toast","quantity":3,"unit":"slice"}]}""")
            assertFalse(reply.isError, reply.text)
            val said = reply.obj["portion"]!!.jsonObject
            val shown = call("get_recipe", asked).obj["portions"]!!.jsonArray[0].jsonObject
            assertEquals(3.0, shown.line(0).num("amount"))
            assertEquals(3.0, shown.line(1).num("amount"))
            assertEquals(said.num("kcal"), shown.num("kcal"), 1e-6)
            assertEquals(said["ingredients"], shown["ingredients"])
        }
    }

    @Test
    fun getRecipeShowsAScaledEntryAtItsScale() {
        val h = harness()
        h.run { call, _, _ ->
            val asked = """{"id":"eggs-toast","people":["thomas"],"occasion":"breakfast","date":"2026-10-26"}"""
            val said = call("set_portion", """{"entry_id":"b1","person":"thomas","scale":0.5}""").obj["portion"]!!.jsonObject
            val shown = call("get_recipe", asked).obj["portions"]!!.jsonArray[0].jsonObject
            assertEquals(said.num("kcal"), shown.num("kcal"), 1e-6)
            assertEquals(said["ingredients"], shown["ingredients"])
        }
    }

    @Test
    fun scaleSetsServingsAndAmountsCanBeCleared() {
        val h = harness()
        h.run { call, _, _ ->
            assertFalse(call("set_portion", """{"entry_id":"b1","person":"thomas","scale":1.5,"amounts":[{"ingredient":1,"quantity":1,"unit":"slice"}]}""").isError)
            val thomas = h.service.snapshot.data.plan.single().attendees.first { it.personId == "thomas" }
            assertEquals(1.5, thomas.servings)
            assertEquals(mapOf("1" to Quantity(1.0, MeasureUnit.SLICE)), thomas.amounts)

            assertFalse(call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[]}""").isError)
            assertEquals(Attendee("thomas", 1.5), h.service.snapshot.data.plan.single().attendees.first { it.personId == "thomas" })
        }
    }

    @Test
    fun badAmountsAreRefusedInPlainWords() {
        val h = harness()
        h.run { call, _, _ ->
            val unknown = call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[{"ingredient":"bacon","quantity":2,"unit":"slice"}]}""")
            assertTrue(unknown.isError && "Eggs" in unknown.text, unknown.text)
            val cup = call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[{"ingredient":"eggs","quantity":1,"unit":"cup"}]}""")
            assertTrue(cup.isError && "can't be measured" in cup.text, cup.text)
            assertTrue(call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[{"ingredient":"eggs","quantity":-1,"unit":"item"}]}""").isError)
            assertTrue(call("set_portion", """{"entry_id":"b1","person":"zed","scale":2}""").isError)
            assertTrue(call("set_portion", """{"entry_id":"b1","person":"thomas"}""").isError)
        }
        // Submitted straight, as a change, the same rules hold.
        assertFailsWith<IllegalArgumentException> {
            runBlocking { h.service.submit(admin, "x", listOf(Change.SetAttendeeAmounts("b1", "thomas", mapOf("5" to Quantity(1.0, MeasureUnit.ITEM))))) }
        }
    }

    @Test
    fun anAgentWithoutPlanRightsProposesAndItCanBeUndone() = runBlocking<Unit> {
        val h = harness(listOf("all=propose"))
        h.run { call, _, _ ->
            val reply = call("set_portion", """{"entry_id":"b1","person":"thomas","amounts":[{"ingredient":"0","quantity":4,"unit":"item"}]}""")
            assertEquals("proposed", reply.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content, reply.text)
            assertEquals(emptyMap(), h.service.snapshot.data.plan.single().attendees.first().amounts)
            val proposalId = reply.obj["result"]!!.jsonObject["proposalId"]!!.jsonPrimitive.content
            h.service.decide(admin, proposalId, approve = true)
        }
        assertEquals(mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)), h.service.snapshot.data.plan.single().attendees.first().amounts)

        val applied = h.service.setPortion(admin, "b1", "thomas", null, listOf("toast" to Quantity(3.0, MeasureUnit.SLICE)))
        assertEquals(mapOf("0" to Quantity(4.0, MeasureUnit.ITEM), "1" to Quantity(3.0, MeasureUnit.SLICE)), h.service.snapshot.data.plan.single().attendees.first().amounts)
        h.service.undo(admin, applied.result.auditId!!)
        assertEquals(mapOf("0" to Quantity(4.0, MeasureUnit.ITEM)), h.service.snapshot.data.plan.single().attendees.first().amounts)
    }
}
