package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** set_meal with replaces moves the planned recipe meal it replaces; set_meals and remove_meal don't. Without replaces a meal is added beside. Recipes are invented for the test. */
class MoveSwappedMealToolTest {
    private val bowls = PlanEntry.ofRecipe("2026-11-02", "lunch", "bowls", listOf(Attendee("thomas"))).copy(cookedOn = "2026-11-01")
    private val box = InventoryItem(
        "box", "Rice bowls", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE,
        recipeId = "bowls", added = "2026-11-01", personId = "thomas",
    )

    // Sunday 1 November. Thomas has the rice bowls he cooked today for Monday's lunch, pasta on Tuesday, and Wednesday's lunch free.
    private fun harness() = ToolHarness("2026-11-01T12:00:00").also { h ->
        runBlocking {
            h.service.submit(
                Principal.admin("x", "x"), "seed",
                listOf(
                    Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                    Change.UpsertRecipe(Recipe("bowls", "Rice bowls", 4.0, emptyList(), storage = Storage(fridgeDays = 4))),
                    Change.UpsertRecipe(Recipe("pasta", "Pasta", 4.0, emptyList())),
                    Change.UpsertPlanEntry(bowls),
                    Change.UpsertPlanEntry(PlanEntry.ofRecipe("2026-11-03", "lunch", "pasta", listOf(Attendee("thomas")))),
                    Change.UpsertPlanEntry(PlanEntry.ofRecipe("2026-11-05", "lunch", "pasta", listOf(Attendee("thomas")))),
                    Change.UpsertInventoryItem(box),
                ),
            )
        }
    }

    @Test
    fun aMealOutMovesThePlannedMealToTheNextFreeLunchInOneChange() {
        val h = harness()
        h.run { call, _, _ ->
            val audit = h.service.store.auditIndex.size
            val r = call("set_meal", """{"date":"2026-11-02","occasion":"lunch","people":["thomas"],"external_name":"Lunch with Sam","kcal":800,"replaces":"${bowls.id}"}""")
            assertTrue(!r.isError, r.text)
            assertEquals(audit + 1, h.service.store.auditIndex.size, "the meal out and the move are one change")

            val moved = r.obj["moved"]!!.jsonArray.single().jsonObject
            assertEquals("2026-11-04", moved["date"]!!.jsonPrimitive.content)
            assertEquals("lunch", moved["occasion"]!!.jsonPrimitive.content)
            assertEquals("Rice bowls moved to 2026-11-04 lunch", moved["message"]!!.jsonPrimitive.content)
            assertNull(moved["useBy"], "four days in the fridge from Sunday lasts to Thursday")

            val plan = h.service.snapshot.data.plan
            val wed = plan.single { it.date == "2026-11-04" }
            assertEquals(MealSource.FromRecipe("bowls"), wed.source)
            assertEquals("2026-11-01", wed.cookedOn)
            assertTrue(plan.single { it.date == "2026-11-02" }.source is MealSource.External)
            assertEquals(listOf(box), h.service.snapshot.data.inventory)

            // Out again on Wednesday: Thursday's lunch is taken, Wednesday's dinner is free.
            val again = call("set_meal", """{"date":"2026-11-04","occasion":"lunch","people":["thomas"],"skip":true,"replaces":"${wed.id}"}""")
            val second = again.obj["moved"]!!.jsonArray.single().jsonObject
            assertEquals("2026-11-04 dinner", second["date"]!!.jsonPrimitive.content + " " + second["occasion"]!!.jsonPrimitive.content, again.text)
        }
    }

    @Test
    fun itSaysWhenTheMoveTakesItPastItsUseBy() {
        val h = harness()
        h.run { call, _, _ ->
            // Wednesday to Friday lunch is full, and dinners aren't in the plan's days: Friday dinner is the first free one.
            call("set_meals", """{"people":["thomas"],"meals":[{"date":"2026-11-04","occasion":"lunch","recipe_id":"pasta"},{"date":"2026-11-02","occasion":"dinner","recipe_id":"pasta"},{"date":"2026-11-03","occasion":"dinner","recipe_id":"pasta"},{"date":"2026-11-04","occasion":"dinner","recipe_id":"pasta"},{"date":"2026-11-05","occasion":"dinner","recipe_id":"pasta"}]}""")
            val r = call("set_meal", """{"date":"2026-11-02","occasion":"lunch","people":["thomas"],"external_name":"Lunch with Sam","replaces":"${bowls.id}"}""")
            val moved = r.obj["moved"]!!.jsonArray.single().jsonObject
            assertEquals("2026-11-06", moved["date"]!!.jsonPrimitive.content, r.text)
            assertEquals("2026-11-05", moved["useBy"]!!.jsonPrimitive.content)
            assertTrue(moved["message"]!!.jsonPrimitive.content.endsWith("after its use-by of 2026-11-05"))
        }
    }

    @Test
    fun setMealsReplacesAndRemoveMealDropsForGood() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("set_meals", """{"people":["thomas"],"meals":[{"date":"2026-11-02","occasion":"lunch","recipe_id":"pasta","replaces":"${bowls.id}"}]}""")
            assertTrue(!r.isError, r.text)
            assertEquals(listOf("2026-11-02", "2026-11-03", "2026-11-05"), h.service.snapshot.data.plan.map { it.date }.sorted())

            // The cooked meal taken off for good: its containers stay in the inventory.
            val h2 = harness()
            h2.run { call2, _, _ ->
                assertTrue(!call2("remove_meal", """{"entry_id":"${bowls.id}"}""").isError)
                assertTrue(h2.service.snapshot.data.plan.none { it.id == bowls.id })
                assertEquals(listOf(box), h2.service.snapshot.data.inventory)
            }
        }
    }

    @Test
    fun aMealAlreadyHadOrInThePastStaysReplaced() {
        val h = harness()
        h.run { call, _, _ ->
            val past = call("set_meal", """{"date":"2026-10-30","occasion":"lunch","people":["thomas"],"external_name":"Soup"}""")
            assertNull(past.obj["moved"])
            call("mark_eaten", """{"entry_id":"${bowls.id}","people":["thomas"]}""")
            val r = call("set_meal", """{"date":"2026-11-02","occasion":"lunch","people":["thomas"],"external_name":"Soup","replaces":"${bowls.id}"}""")
            assertNull(r.obj["moved"], r.text)
            assertTrue(h.service.snapshot.data.plan.none { (it.source as? MealSource.FromRecipe)?.recipeId == "bowls" })
        }
    }

    @Test
    fun aMealAddedWithoutReplacesSitsBesideThePlannedOneAndNothingMoves() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("set_meal", """{"date":"2026-11-02","occasion":"lunch","people":["thomas"],"external_name":"Lunch with Sam","kcal":800}""")
            assertTrue(!r.isError, r.text)
            assertNull(r.obj["moved"])
            assertEquals("${bowls.id}~2", r.obj["entryId"]!!.jsonPrimitive.content)
            val lunch = h.service.snapshot.data.plan.filter { it.date == "2026-11-02" && it.occasionId == "lunch" }
            assertEquals(listOf(bowls.id, "${bowls.id}~2"), lunch.map { it.id })
            assertEquals(MealSource.FromRecipe("bowls"), lunch.first().source)
        }
    }
}
