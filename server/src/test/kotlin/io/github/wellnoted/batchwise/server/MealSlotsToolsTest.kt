package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Several meals in an occasion, fixed shares of a recipe, and move_meal, over MCP. Recipes are invented. */
class MealSlotsToolsTest {
    private val admin = Principal.admin("x", "x")
    private val egg = Food("food:egg", "Egg", Nutrients(kcal = 143.0, proteinG = 12.6, fatG = 9.5, carbsTotalG = 0.7), unitWeightsG = mapOf("item" to 50.0), defaultRole = Role.PROTEIN)
    private val toast = Food("food:toast", "Toast", Nutrients(kcal = 265.0, proteinG = 9.0, fatG = 3.2, carbsTotalG = 49.0), unitWeightsG = mapOf("slice" to 30.0), defaultRole = Role.CARB)

    /** Two servings: 6 eggs and 4 slices, 300 g of egg and 120 g of toast, 747 kcal for all of it. */
    private val pizza = Recipe(
        "pizza", "Test Pizza", 2.0,
        listOf(
            RecipeIngredient("Eggs", egg.id, 6.0, MeasureUnit.ITEM, role = Role.PROTEIN),
            RecipeIngredient("Toast", toast.id, 4.0, MeasureUnit.SLICE, role = Role.CARB),
        ),
    )
    private val wholeKcal = 6 * 50 * 1.43 + 4 * 30 * 2.65
    private val day = "2026-10-26"

    private fun harness() = ToolHarness("2026-10-26T08:00:00").also { h ->
        runBlocking {
            h.service.submit(
                admin, "seed",
                listOf(
                    Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2000.0)),
                    Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 2000.0)),
                    Change.UpsertFood(egg), Change.UpsertFood(toast), Change.UpsertRecipe(pizza),
                ),
            )
        }
    }

    private fun JsonObject.num(k: String) = this[k]!!.jsonPrimitive.double

    @Test
    fun splitMakesEachPersonAFixedShareOfTheWholeRecipeAndTheDayEndsOver() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas","ande"],"recipe_id":"pizza","split":2}""")
            assertFalse(r.isError, r.text)
            val entry = h.service.snapshot.data.plan.single()
            assertEquals(listOf(0.5, 0.5), entry.attendees.map { it.share })

            // Each eats half the recipe as written, far above a 600 kcal dinner, and nothing squeezes it.
            val p = call("set_portion", """{"entry_id":"${entry.id}","person":"thomas","share":0.5}""").obj["portion"]!!.jsonObject
            assertEquals("share", p["mode"]!!.jsonPrimitive.content)
            assertEquals(wholeKcal / 2, p.num("kcal"), 1.0)
            assertTrue(p.num("kcal") > 600 * 0.6)
            assertNull(p["balancing"])
        }
    }

    @Test
    fun aShareCanBeRecordedAfterwardsAndClearedBackToASizedPortion() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza"}""")
            val id = h.service.snapshot.data.plan.single().id
            val sized = call("set_portion", """{"entry_id":"$id","person":"thomas","scale":1}""").obj["portion"]!!.jsonObject.num("kcal")
            assertEquals(600.0, sized, 600 * 0.05)

            val third = call("set_portion", """{"entry_id":"$id","person":"thomas","split":3}""").obj["portion"]!!.jsonObject
            assertEquals(wholeKcal / 3, third.num("kcal"), wholeKcal / 3 * 0.15) // slices round to whole ones
            assertEquals(1.0 / 3, h.service.snapshot.data.plan.single().attendees.single().share!!, 1e-9)

            val back = call("set_portion", """{"entry_id":"$id","person":"thomas","share":0}""").obj["portion"]!!.jsonObject
            assertEquals(sized, back.num("kcal"), 1e-6)
            assertNull(h.service.snapshot.data.plan.single().attendees.single().share)
            assertTrue(call("set_portion", """{"entry_id":"$id","person":"thomas","share":1,"split":2}""").isError)
        }
    }

    @Test
    fun sharesAreOnlyForRecipeMealsAndNeedSensibleNumbers() {
        val h = harness()
        h.run { call, _, _ ->
            val out = call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"external_name":"Pizza place","kcal":1600,"split":2}""")
            assertTrue(out.isError && "external_name" in out.text, out.text)
            assertTrue(call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza","split":2,"share":0.5}""").isError)
            assertTrue(call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza","split":0}""").isError)
            assertTrue(call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza","weight":0}""").isError)
            assertTrue(h.service.snapshot.data.plan.isEmpty())
        }
    }

    @Test
    fun weightsSetEachMealsPartOfTheOccasionsCalories() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza"}""")
            val second = call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza","weight":3}""").obj["entryId"]!!.jsonPrimitive.content
            val first = h.service.snapshot.data.plan.first().id
            assertEquals("$day:dinner:thomas~2", second)
            assertEquals(2, h.service.snapshot.data.plan.size)

            val a = call("set_portion", """{"entry_id":"$first","person":"thomas","scale":1}""").obj["portion"]!!.jsonObject.num("targetKcal")
            val b = call("set_portion", """{"entry_id":"$second","person":"thomas","scale":1}""").obj["portion"]!!.jsonObject.num("targetKcal")
            assertEquals(600.0 * 0.25, a, 1e-6)
            assertEquals(600.0 * 0.75, b, 1e-6)
        }
    }

    @Test
    fun moveMealPutsAMealAtAnotherOccasionKeepingItsState() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza","eaten":true}""")
            val id = h.service.snapshot.data.plan.single().id
            val r = call("move_meal", """{"entry_id":"$id","occasion":"snack1"}""")
            assertFalse(r.isError, r.text)
            val moved = h.service.snapshot.data.plan.single()
            assertEquals("snack1", moved.occasionId)
            assertEquals("$day:snack1:thomas", moved.id)
            assertEquals(day, moved.cookedOn)
            assertEquals(listOf(moved.id), h.service.snapshot.data.eaten.map { it.entryId })

            assertEquals("unchanged", call("move_meal", """{"entry_id":"${moved.id}","occasion":"snack1"}""").obj["status"]!!.jsonPrimitive.content)
            val later = call("move_meal", """{"entry_id":"${moved.id}","occasion":"breakfast","date":"2026-10-27"}""")
            assertFalse(later.isError, later.text)
            assertEquals("2026-10-27:breakfast:thomas", h.service.snapshot.data.plan.single().id)
        }
    }

    @Test
    fun nothingMovesIntoOrOutOfDrinksAndUnknownMealsAreRefused() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_meal", """{"date":"$day","occasion":"dinner","people":["thomas"],"recipe_id":"pizza"}""")
            val id = h.service.snapshot.data.plan.single().id
            val into = call("move_meal", """{"entry_id":"$id","occasion":"drinks"}""")
            assertTrue(into.isError && "drinks" in into.text, into.text)
            assertTrue(call("move_meal", """{"entry_id":"nope","occasion":"lunch"}""").isError)
            assertEquals("dinner", h.service.snapshot.data.plan.single().occasionId)
        }
    }

    @Test
    fun theOldSwapPathsStillWork() {
        val h = harness()
        h.run { call, _, _ ->
            call("set_meal", """{"date":"2026-10-28","occasion":"dinner","people":["thomas"],"recipe_id":"pizza"}""")
            val id = h.service.snapshot.data.plan.single().id
            // Replacing by id takes that entry's place (the planned recipe meal moves on, since it was bought).
            val swap = call("set_meal", """{"date":"2026-10-28","occasion":"dinner","people":["thomas"],"external_name":"Out","replaces":"$id"}""")
            assertFalse(swap.isError, swap.text)
            assertTrue(h.service.snapshot.data.plan.any { it.source is MealSource.External })
            assertEquals(1, h.service.snapshot.data.plan.count { it.source is MealSource.FromRecipe })
            // And remove_meal.
            val out = h.service.snapshot.data.plan.first { it.source is MealSource.External }.id
            assertFalse(call("remove_meal", """{"entry_id":"$out"}""").isError)
            assertTrue(h.service.snapshot.data.plan.none { it.source is MealSource.External })
            assertTrue(call("set_meal", """{"date":"2026-10-28","occasion":"dinner","people":["thomas"],"skip":true,"replaces":"missing"}""").isError)
        }
    }

    @Test
    fun createPlanBatchOnceIsOneCookPerDayAndSpreadKeepsPortionsPerCook() {
        fun body(batch: String?) = CreatePlanBody(
            days = listOf(day), occasions = listOf("dinner"), people = mapOf("thomas" to listOf("dinner")), portionsPerCook = 5, batch = batch,
        )
        assertEquals(1, body("once").request().portionsPerCook)
        assertEquals(5, body("spread").request().portionsPerCook)
        assertEquals(5, body(null).request().portionsPerCook)
        assertFailsWith<IllegalArgumentException> { body("week").request() }
    }
}
