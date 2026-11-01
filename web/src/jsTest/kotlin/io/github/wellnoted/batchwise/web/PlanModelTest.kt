package io.github.wellnoted.batchwise.web

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Records requests and answers by "METHOD path-prefix". */
private class Server : Transport {
    class Call(val method: String, val path: String, val body: String?)

    val calls = mutableListOf<Call>()
    val answers = mutableMapOf<String, HttpResult>()

    override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
        calls += Call(method, path, body)
        return answers.entries.firstOrNull { (k, _) -> "$method $path".startsWith(k) }?.value
            ?: HttpResult(404, """{"error":"no route $method $path"}""")
    }
}

private fun week(meals: String = "[]") =
    """{"from":"2026-10-26","to":"2026-11-01","today":"2026-11-01","days":[{"date":"2026-11-01","meals":$meals,"people":[
       {"personId":"thomas","name":"Thomas","targetKcal":2200.0,"plannedKcal":650.0,"eatenKcal":0.0,"occasions":[{"id":"dinner","label":"Dinner"}]}]}]}"""

class PlanModelTest {
    @Test
    fun weeksStartOnMonday() {
        assertEquals(6, Week.weekday("2026-11-01"), "1 November 2026 is a Sunday")
        assertEquals(0, Week.weekday("2026-11-02"))
        assertEquals("2026-10-26", Week.monday("2026-11-01"))
        assertEquals("2026-11-02", Week.monday("2026-11-02"))
        assertEquals(7, Week.days("2026-10-26").size)
        assertEquals("Sun 1 Nov", Week.label("2026-11-01"))
        assertEquals("Thu 1 Jan", Week.label("1970-01-01"))
    }

    @Test
    fun loadingAskForTheWholeWeek() = runTest {
        val server = Server().apply { answers["GET /api/days"] = HttpResult(200, week()) }
        val model = PlanModel(BatchWiseApi(server), "2026-11-01")
        model.load()
        assertEquals("/api/days?from=2026-10-26&to=2026-11-01", server.calls.single().path)
        assertEquals("Thomas", model.selectedDay!!.people.single().name)
    }

    @Test
    fun addingAMealRunsSetMealAndReloads() = runTest {
        val server = Server().apply {
            answers["POST /api/tools/set_meal"] = HttpResult(200, """{"result":{"entryId":"e1","result":{"status":"applied","changes":[]}}}""")
            answers["GET /api/days"] = HttpResult(200, week("""[{"entryId":"e1","occasionId":"dinner","kind":"recipe","title":"Chicken Rice Bowl","people":["thomas"]}]"""))
        }
        val model = PlanModel(BatchWiseApi(server), "2026-11-01")
        assertTrue(model.addRecipe("2026-11-01", "dinner", listOf("thomas", "ande"), "bowl"))
        val body = Json.parseToJsonElement(server.calls.first().body!!).jsonObject
        assertEquals("bowl", body["recipe_id"]!!.jsonPrimitive.content)
        assertEquals(listOf("thomas", "ande"), body["people"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("GET", server.calls.last().method, "the plan is reloaded after a change")
        assertEquals("Chicken Rice Bowl", model.selectedDay!!.meals.single().title)
        assertNull(model.error)
        assertFalse(model.busy)
    }

    @Test
    fun aRefusedChangeShowsWhy() = runTest {
        val server = Server().apply { answers["POST /api/tools/move_meal"] = HttpResult(400, """{"error":"Drinks can't be moved this way"}""") }
        val model = PlanModel(BatchWiseApi(server), "2026-11-01")
        assertFalse(model.move("e1", "drinks", "2026-11-01"))
        assertEquals("Drinks can't be moved this way", model.error)
        assertEquals(1, server.calls.size, "nothing reloads after a refusal")
    }

    @Test
    fun portionsEatenAndRemovalSendTheirTools() = runTest {
        val server = Server().apply {
            answers["POST /api/tools/"] = HttpResult(200, """{"result":{}}""")
            answers["GET /api/days"] = HttpResult(200, week())
        }
        val model = PlanModel(BatchWiseApi(server), "2026-11-01")
        model.portion("e1", "thomas", share = 0.5)
        model.eaten("e1", "thomas", on = false)
        model.remove("e1")
        val posts = server.calls.filter { it.method == "POST" }
        assertEquals(listOf("/api/tools/set_portion", "/api/tools/mark_eaten", "/api/tools/remove_meal"), posts.map { it.path })
        assertEquals("0.5", Json.parseToJsonElement(posts[0].body!!).jsonObject["share"]!!.jsonPrimitive.content)
        assertEquals("false", Json.parseToJsonElement(posts[1].body!!).jsonObject["eaten"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPlanRequestGivesEveryoneTheChosenOccasions() {
        val model = PlanModel(BatchWiseApi(Server()), "2026-11-01")
        val r = model.planRequest(listOf("2026-11-02"), listOf("lunch", "dinner"), listOf("thomas", "ande"), perCook = 3, seed = 2, apply = false)
        assertEquals(listOf("lunch", "dinner"), r["people"]!!.jsonObject["ande"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("3", r["portions_per_cook"]!!.jsonPrimitive.content)
        assertEquals("false", r["apply"]!!.jsonPrimitive.content)
    }

    @Test
    fun onlyPlanChangesReloadThePlan() {
        val model = PlanModel(BatchWiseApi(Server()), "2026-11-01")
        assertTrue(model.touchedBy(listOf("plan:2026-11-01:dinner:thomas"), truncated = false))
        assertTrue(model.touchedBy(emptyList(), truncated = true))
        assertFalse(model.touchedBy(listOf("match:onion"), truncated = false))
    }
}
