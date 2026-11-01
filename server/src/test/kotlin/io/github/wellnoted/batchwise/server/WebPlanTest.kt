package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The browser's meal plan: the days view, and plan changes through the tool route. */
class WebPlanTest {
    private val agentToken = "bw_agent_claude"

    private val chicken = Food("chicken", "Chicken breast", Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6), storeSection = "Meat")
    private val rice = Food("rice", "Rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2), storeSection = "Grains")
    private val bowl = Recipe(
        "bowl", "Chicken Rice Bowl", 4.0,
        listOf(
            RecipeIngredient("Chicken breast", "chicken", 600.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Rice", "rice", 800.0, MeasureUnit.G, role = Role.CARB),
        ),
        tags = setOf("dinner"),
    )

    private class Env(val store: FileStore, val client: HttpClient, val cookie: String, val today: String)

    private fun withBrowser(block: suspend Env.() -> Unit) {
        val dir = Files.createTempDirectory("bw-web-plan")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(
                Change.UpsertFood(chicken), Change.UpsertFood(rice), Change.UpsertRecipe(bowl),
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0)),
            ))
            store.updateTokens { it + TokenRecord("agent", "claude", Tokens.hash(agentToken), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t") }
        }
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString()))
        testApplication {
            application { batchWiseModule(service, config, PageFetcher()) }
            val c = createClient { defaultRequest { header(HttpHeaders.Host, "localhost") } }
            val (code, _) = BrowserSignIn(FileStore(dir)).createCode("cli", "thomas")
            val signIn = c.post("/api/web/session") { header("X-BatchWise-Csrf", "1"); setBody("""{"code":"$code","deviceName":"Laptop"}""") }
            val cookie = "bw_session=" + signIn.headers.getAll(HttpHeaders.SetCookie)!!.first { it.startsWith("bw_session=") }.substringAfter('=').substringBefore(';')
            val today = json(signIn.bodyAsText())["today"]!!.jsonPrimitive.content
            Env(store, c, cookie, today).block()
        }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private suspend fun Env.tool(name: String, args: String): HttpResponse = client.post("/api/tools/$name") {
        header(HttpHeaders.Cookie, cookie); header("X-BatchWise-Csrf", "1"); setBody(args)
    }

    private suspend fun Env.day(date: String = today): JsonObject {
        val r = client.get("/api/days?from=$date") { header(HttpHeaders.Cookie, cookie) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return json(r.bodyAsText())["days"]!!.jsonArray.single().jsonObject
    }

    private fun JsonObject.meals() = this["meals"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.person(id: String) = this["people"]!!.jsonArray.map { it.jsonObject }.single { it["personId"]!!.jsonPrimitive.content == id }
    private fun JsonObject.num(k: String) = this[k]!!.jsonPrimitive.content.toDouble()

    @Test
    fun aBrowserPlansAMealAndSeesEachPortion() = withBrowser {
        val added = tool("set_meal", """{"date":"$today","occasion":"dinner","people":["thomas","ande"],"recipe_id":"bowl"}""")
        assertEquals(HttpStatusCode.OK, added.status, added.bodyAsText())
        val result = json(added.bodyAsText())["result"]!!.jsonObject
        val entryId = result["entryId"]!!.jsonPrimitive.content
        assertEquals("applied", result["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)

        val meal = day().meals().single()
        assertEquals(entryId, meal["entryId"]!!.jsonPrimitive.content)
        assertEquals("Chicken Rice Bowl", meal["title"]!!.jsonPrimitive.content)
        val portions = meal["portions"]!!.jsonArray.map { it.jsonObject }
        assertEquals(setOf("thomas", "ande"), portions.map { it["personId"]!!.jsonPrimitive.content }.toSet())
        val thomasKcal = portions.single { it["personId"]!!.jsonPrimitive.content == "thomas" }.num("kcal")
        val andeKcal = portions.single { it["personId"]!!.jsonPrimitive.content == "ande" }.num("kcal")
        assertTrue(thomasKcal > andeKcal, "portions are sized to each person: $thomasKcal vs $andeKcal")

        val thomas = day().person("thomas")
        assertEquals(thomasKcal, thomas.num("plannedKcal"), 0.5)
        assertEquals(0.0, thomas.num("eatenKcal"))
        assertTrue(thomas.num("targetKcal") in 2100.0..2300.0, "day target ${thomas.num("targetKcal")}")
        assertTrue(thomas["occasions"]!!.jsonArray.isNotEmpty())

        // Recorded as this browser's change, not an assistant's.
        val audit = client.get("/api/audit?limit=1") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertFalse(Json.parseToJsonElement(audit).jsonArray.single().jsonObject["byAssistant"]!!.jsonPrimitive.content.toBoolean(), audit)
        assertEquals("Laptop", Json.parseToJsonElement(audit).jsonArray.single().jsonObject["actorName"]!!.jsonPrimitive.content)
    }

    @Test
    fun eatenMovedPortionedAndRemoved() = withBrowser {
        val entryId = json(tool("set_meal", """{"date":"$today","occasion":"dinner","people":["thomas"],"recipe_id":"bowl"}""").bodyAsText())["result"]!!
            .jsonObject["entryId"]!!.jsonPrimitive.content
        val planned = day().person("thomas").num("plannedKcal")

        assertEquals(HttpStatusCode.OK, tool("mark_eaten", """{"entry_id":"$entryId","people":["thomas"]}""").status)
        assertEquals(listOf("thomas"), day().meals().single()["eatenBy"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(planned, day().person("thomas").num("eatenKcal"), 0.5)

        val bigger = tool("set_portion", """{"entry_id":"$entryId","person":"thomas","scale":1.5}""")
        assertEquals(HttpStatusCode.OK, bigger.status, bigger.bodyAsText())
        assertTrue(day().person("thomas").num("plannedKcal") > planned * 1.4)

        val moved = tool("move_meal", """{"entry_id":"$entryId","occasion":"lunch"}""")
        assertEquals(HttpStatusCode.OK, moved.status, moved.bodyAsText())
        val newId = json(moved.bodyAsText())["result"]!!.jsonObject["entryId"]!!.jsonPrimitive.content
        assertEquals("lunch", day().meals().single()["occasionId"]!!.jsonPrimitive.content)

        assertEquals(HttpStatusCode.OK, tool("remove_meal", """{"entry_id":"$newId"}""").status)
        assertTrue(day().meals().isEmpty())
    }

    @Test
    fun toolMistakesAndStrangersAreRefused() = withBrowser {
        val bad = tool("set_meal", """{"date":"$today","occasion":"dinner","people":["thomas"],"recipe_id":"no-such-recipe"}""")
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertTrue(json(bad.bodyAsText())["error"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals(HttpStatusCode.NotFound, tool("no_such_tool", "{}").status)
        assertEquals(HttpStatusCode.BadRequest, tool("get_plan", "[1,2]").status)
        // Assistants keep using /mcp; this route is for household devices.
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/tools/get_plan") { bearerAuth(agentToken); setBody("""{"from":"$today"}""") }.status)
        // Cookie writes still need the CSRF header.
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/tools/remove_meal") { header(HttpHeaders.Cookie, cookie); setBody("{}") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/days?from=2026-01-01&to=2026-03-01") { header(HttpHeaders.Cookie, cookie) }.status)
    }

    @Test
    fun searchAndCreatePlanWorkThroughTheirTools() = withBrowser {
        val found = json(tool("search_recipes", """{"query":"chicken"}""").bodyAsText())["result"]!!.jsonArray
        assertEquals("bowl", found.single().jsonObject["id"]!!.jsonPrimitive.content)
        val preview = tool("create_plan", """{"from":"$today","occasions":["dinner"],"people":{"thomas":["dinner"]},"portions_per_cook":1}""")
        assertEquals(HttpStatusCode.OK, preview.status, preview.bodyAsText())
        assertEquals("preview", json(preview.bodyAsText())["result"]!!.jsonObject["status"]!!.jsonPrimitive.content)
    }
}
