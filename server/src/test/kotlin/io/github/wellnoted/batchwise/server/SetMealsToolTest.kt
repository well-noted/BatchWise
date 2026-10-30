package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** set_meals: a week of chosen meals as one change. Recipes are invented for the test. */
class SetMealsToolTest {
    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-11-01T12:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(
                Principal.admin("x", "x"), "seed",
                listOf(
                    Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                    Change.UpsertPerson(Person("ana", "Ana", kcalOverride = 1800.0)),
                    Change.UpsertRecipe(Recipe("tacos", "Tacos", 4.0, emptyList())),
                    Change.UpsertRecipe(Recipe("pasta", "Pasta", 4.0, emptyList())),
                ),
            )
        }
    }

    private val week = (2..8).joinToString(",") { d ->
        """{"date":"2026-11-0$d","occasion":"dinner","recipe_id":"${if (d % 2 == 0) "tacos" else "pasta"}"}"""
    }

    @Test
    fun setsAWeekAsOneChange() {
        val h = harness()
        h.run { call, _, _ ->
            val auditBefore = h.service.store.auditIndex.size
            val r = call("set_meals", """{"people":["thomas","ana"],"meals":[$week,{"date":"2026-11-03","occasion":"lunch","people":["ana"],"external_name":"Café soup","kcal":450}]}""")
            assertTrue(!r.isError, r.text)
            assertEquals(8, r.obj["entries"]!!.jsonArray.size)
            assertEquals("applied", r.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content, r.text)
            assertEquals(auditBefore + 1, h.service.store.auditIndex.size, "one change for the whole week")

            val plan = h.service.snapshot.data.plan
            assertEquals(8, plan.size)
            val dinners = plan.filter { it.occasionId == "dinner" }
            assertEquals(7, dinners.size)
            assertTrue(dinners.all { e -> e.attendees.map { it.personId }.toSet() == setOf("thomas", "ana") })
            assertEquals(MealSource.FromRecipe("tacos"), dinners.first { it.date == "2026-11-02" }.source)
            assertEquals(listOf("ana"), plan.first { it.occasionId == "lunch" }.attendees.map { it.personId })

            // Setting the same slots again adds meals beside them; replaces names the one to swap out.
            assertTrue(!call("set_meals", """{"people":["thomas","ana"],"meals":[$week]}""").isError)
            assertEquals(15, h.service.snapshot.data.plan.size)
            val first = "2026-11-02:dinner:ana+thomas"
            assertTrue(!call("set_meals", """{"people":["thomas","ana"],"meals":[{"date":"2026-11-02","occasion":"dinner","recipe_id":"pasta","replaces":"$first"}]}""").isError)
            assertEquals(15, h.service.snapshot.data.plan.size)
            assertEquals(MealSource.FromRecipe("pasta"), h.service.snapshot.data.plan.first { it.id == first }.source)
        }
    }

    @Test
    fun oneBadMealSetsNothing() {
        val h = harness()
        h.run { call, _, _ ->
            val missing = call("set_meals", """{"people":["thomas"],"meals":[$week,{"date":"2026-11-09","occasion":"dinner","recipe_id":"tacoz"}]}""")
            assertTrue(missing.isError)
            assertTrue(missing.text.contains("meal 8 (2026-11-09 dinner): no recipe tacoz"), missing.text)

            val badDate = call("set_meals", """{"people":["thomas"],"meals":[{"date":"Monday","occasion":"dinner","recipe_id":"tacos"}]}""")
            assertTrue(badDate.isError && badDate.text.contains("meal 1 (Monday dinner)"), badDate.text)

            val noPeople = call("set_meals", """{"meals":[{"date":"2026-11-02","occasion":"dinner","recipe_id":"tacos"}]}""")
            assertTrue(noPeople.isError && noPeople.text.contains("people is required"), noPeople.text)

            val nothing = call("set_meals", """{"people":["thomas"],"meals":[$week,{"date":"2026-11-02","occasion":"dinner","skip":true,"replaces":"nope"}]}""")
            assertTrue(nothing.isError && nothing.text.contains("no planned meal nope"), nothing.text)

            assertTrue(h.service.snapshot.data.plan.isEmpty())
        }
    }

    @Test
    fun anAgentThatProposesMakesOneProposal() {
        val h = harness(listOf("all=propose"))
        h.run { call, _, _ ->
            val r = call("set_meals", """{"people":["thomas"],"meals":[$week]}""")
            assertEquals("proposed", r.obj["result"]!!.jsonObject["status"]!!.jsonPrimitive.content, r.text)
            assertEquals(1, h.service.store.proposals.size)
            assertTrue(h.service.snapshot.data.plan.isEmpty())
        }
    }

    @Test
    fun mealsAlreadyHadAreMarkedEatenAndMadeThatDay() {
        val h = harness()
        h.run { call, _, _ ->
            val auditBefore = h.service.store.auditIndex.size
            val r = call(
                "set_meals",
                """{"people":["thomas","ana"],"meals":[{"date":"2026-10-30","occasion":"dinner","recipe_id":"tacos","eaten":true},{"date":"2026-11-02","occasion":"dinner","recipe_id":"pasta"}]}""",
            )
            assertTrue(!r.isError, r.text)
            assertEquals(auditBefore + 1, h.service.store.auditIndex.size, "the meals and the eaten marks are one change")
            val plan = h.service.snapshot.data.plan
            assertEquals("2026-10-30", plan.first { it.date == "2026-10-30" }.cookedOn)
            assertEquals(null, plan.first { it.date == "2026-11-02" }.cookedOn)
            assertEquals(setOf("thomas", "ana"), h.service.snapshot.data.eaten.filter { it.entryId == plan.first { e -> e.date == "2026-10-30" }.id }.map { it.personId }.toSet())

            val skipped = call("set_meals", """{"people":["thomas"],"meals":[{"date":"2026-10-31","occasion":"lunch","skip":true,"eaten":true}]}""")
            assertTrue(skipped.isError && "can't be eaten" in skipped.text, skipped.text)
        }
    }
}
