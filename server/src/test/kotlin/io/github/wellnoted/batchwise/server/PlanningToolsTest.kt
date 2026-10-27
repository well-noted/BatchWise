package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dislikes, create_plan and prep_session over MCP and REST. Recipes are invented for the test. */
class PlanningToolsTest {
    private class Reply(val text: String, val isError: Boolean) {
        val json get() = Json.parseToJsonElement(text)
    }

    private val dir = Files.createTempDirectory("bw-planning")
    private val admin = Principal.admin("x", "x")

    private fun seeded(scopes: List<String> = listOf("all=direct")): BatchWiseService {
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens { it + TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(scopes), createdAt = "t") }
        }
        val s = BatchWiseService(store, foodsDbPath = dir.resolve("foods.sqlite"))
        runBlocking {
            s.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1500.0, restrictions = listOf(Restriction(DietRule.VEGETARIAN, Severity.PREFERENCE)))),
                Change.UpsertFood(chicken), Change.UpsertFood(rice), Change.UpsertFood(beans),
            ) + recipes.map { Change.UpsertRecipe(it) })
        }
        return s
    }

    private val chicken = Food("food:chicken", "Chicken thigh", Nutrients(kcal = 180.0, proteinG = 24.0, fatG = 9.0), traits = setOf(FoodTrait.POULTRY), defaultRole = Role.PROTEIN)
    private val rice = Food("food:rice", "Brown rice, cooked", Nutrients(kcal = 120.0, proteinG = 2.6, fatG = 1.0, carbsTotalG = 25.0), defaultRole = Role.CARB)
    private val beans = Food("food:beans", "Black beans, cooked", Nutrients(kcal = 130.0, proteinG = 8.9, fatG = 0.5, carbsTotalG = 23.7), defaultRole = Role.PROTEIN)

    private fun dish(id: String, title: String, protein: Food, prep: Int = 25) = Recipe(
        id, title, 4.0,
        listOf(RecipeIngredient(protein.name, protein.id, 500.0, MeasureUnit.G, role = Role.PROTEIN), RecipeIngredient(rice.name, rice.id, 600.0, MeasureUnit.G, role = Role.CARB)),
        tags = setOf("meal:main"), prepMinutes = prep,
    )

    private val recipes = listOf(
        dish("d1", "Sticky chicken and rice", chicken),
        dish("d2", "Chicken burrito bowl", chicken),
        dish("d3", "Bean and rice skillet", beans),
        dish("d4", "Smoky bean chili with mushrooms", beans),
        dish("d5", "Slow bean stew", beans, prep = 120),
    )

    private val createArgs = """{"from":"2026-11-02","to":"2026-11-07","occasions":["lunch","dinner"],"people":{"thomas":["lunch","dinner"],"ande":["dinner"]},"portions_per_cook":3,"seed":7"""

    private fun withMcp(
        s: BatchWiseService,
        block: suspend (call: suspend (tool: String, args: String) -> Reply, post: suspend (path: String, body: String) -> String) -> Unit,
    ) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(s, config, PageFetcher()) }
            block({ tool, args ->
                val body = client.post("/mcp") {
                    bearerAuth("bw_agent")
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }.bodyAsText().let { Json.parseToJsonElement(it).jsonObject }
                // A tool the token can't see is a protocol error, not a tool result.
                val res = body["result"]?.jsonObject
                if (res == null) Reply(body["error"].toString(), true)
                else Reply(res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content, res["isError"]?.jsonPrimitive?.content == "true")
            }, { path, body ->
                client.post(path) {
                    bearerAuth("bw_admin")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }.bodyAsText()
            })
        }
    }

    @Test
    fun dislikesAreHouseholdDataAgentsCanSet() {
        val s = seeded()
        withMcp(s) { call, _ ->
            val set = call("set_dislikes", """{"words":[" Mushroom ","olives","mushroom"]}""")
            assertTrue(set.text.contains("applied"), set.text)
            assertEquals(listOf("mushroom", "olives"), s.snapshot.data.household.dislikes)
            assertEquals("unchanged", call("set_dislikes", """{"words":["mushroom","olives"]}""").json.jsonObject["status"]!!.jsonPrimitive.content)

            val household = call("get_household", "{}").json.jsonObject
            assertEquals(listOf("mushroom", "olives"), household["dislikes"]!!.jsonArray.map { it.jsonPrimitive.content })

            val auditId = set.json.jsonObject["result"]!!.jsonObject["auditId"]!!.jsonPrimitive.content
            s.undo(admin, auditId)
            assertEquals(emptyList(), s.snapshot.data.household.dislikes, "undoable")
        }
    }

    @Test
    fun aReadOnlyHouseholdTokenCantSetDislikes() {
        val s = seeded(listOf("household=read"))
        withMcp(s) { call, _ ->
            assertTrue(call("set_dislikes", """{"words":["olives"]}""").isError)
            assertEquals(emptyList(), s.snapshot.data.household.dislikes)
        }
    }

    @Test
    fun createPlanPreviewsThenAppliesAsOneUndoableChange() {
        val s = seeded()
        withMcp(s) { call, _ ->
            assertTrue(call("set_dislikes", """{"words":["mushroom"]}""").text.contains("applied"))
            val preview = call("create_plan", "$createArgs}")
            assertTrue(!preview.isError, preview.text)
            val p = preview.json.jsonObject
            assertEquals("preview", p["status"]!!.jsonPrimitive.content)
            assertTrue(s.snapshot.data.plan.isEmpty(), "a preview saves nothing")
            val chunks = p["chunks"]!!.jsonArray.map { it.jsonObject }
            assertEquals(4, chunks.size, p.toString())
            assertEquals(12, p["entries"]!!.jsonPrimitive.content.toInt())
            val dinners = chunks.filter { it["occasion"]!!.jsonPrimitive.content == "dinner" }
            assertTrue(dinners.all { it["recipeId"]!!.jsonPrimitive.content in setOf("d3", "d5") }, "Ande is vegetarian: $dinners")
            assertTrue(chunks.none { it["recipeId"]!!.jsonPrimitive.content == "d4" }, "mushrooms are disliked")
            assertEquals(listOf("ande", "thomas"), dinners.first()["people"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertTrue(chunks.first()["title"]!!.jsonPrimitive.content.isNotBlank())
            val lunch = chunks.first { it["occasion"]!!.jsonPrimitive.content == "lunch" }
            assertTrue(lunch["alternatives"]!!.jsonArray.all { it.jsonObject["title"]!!.jsonPrimitive.content.isNotBlank() })

            val applied = call("create_plan", "$createArgs,\"apply\":true}").json.jsonObject
            assertEquals("applied", applied["status"]!!.jsonPrimitive.content)
            assertEquals(chunks, applied["chunks"]!!.jsonArray.map { it.jsonObject }, "the same seed gives the previewed plan")
            assertEquals(12, s.snapshot.data.plan.size)
            val auditId = applied["result"]!!.jsonObject["auditId"]!!.jsonPrimitive.content
            assertEquals(1, s.store.auditIndex.count { it.summary.startsWith("Create plan") }, "one audit event")
            s.undo(admin, auditId)
            assertTrue(s.snapshot.data.plan.isEmpty())

            assertTrue(call("create_plan", """{"days":["2026-11-02"],"occasions":["lunch"],"people":{"nobody":["lunch"]}}""").isError)
            assertTrue(call("create_plan", """{"occasions":["lunch"],"people":{"thomas":["lunch"]}}""").isError, "days are required")
        }
    }

    @Test
    fun aProposeTokenGetsOneProposalForTheWholePlan() {
        val s = seeded(listOf("all=propose"))
        withMcp(s) { call, _ ->
            val applied = call("create_plan", "$createArgs,\"apply\":true}").json.jsonObject
            assertEquals("proposed", applied["status"]!!.jsonPrimitive.content)
            assertEquals(1, s.store.proposals.size)
            assertEquals(12, s.store.proposals.single().changes.size)
            assertTrue(s.snapshot.data.plan.isEmpty())
        }
    }

    @Test
    fun restGeneratesThePreviewAndSwapReplacesAChunk() {
        val s = seeded()
        withMcp(s) { call, post ->
            val preview = Json.parseToJsonElement(post("/api/plan/generate", "$createArgs,\"max_prep_minutes\":60}")).jsonObject
            assertEquals("preview", preview["status"]!!.jsonPrimitive.content, preview.toString())
            assertTrue(preview["chunks"]!!.jsonArray.none { it.jsonObject["recipeId"]!!.jsonPrimitive.content == "d5" }, "too slow")
            assertTrue(s.snapshot.data.plan.isEmpty())

            call("create_plan", "$createArgs,\"apply\":true}")
            val lunch = s.snapshot.data.plan.filter { it.occasionId == "lunch" && it.date <= "2026-11-04" }
            assertEquals(3, lunch.size)
            val swapped = call("swap_plan_chunk", """{"days":["2026-11-02","2026-11-03","2026-11-04"],"occasion":"lunch","people":["thomas"],"recipe_id":"d5"}""")
            assertTrue(swapped.text.contains("applied"), swapped.text)
            val after = s.snapshot.data.plan.filter { it.occasionId == "lunch" && it.date <= "2026-11-04" }
            assertEquals(3, after.size)
            assertTrue(after.all { (it.source as MealSource.FromRecipe).recipeId == "d5" })
            assertTrue(call("swap_plan_chunk", """{"days":["2026-11-02"],"occasion":"lunch","people":["thomas"],"recipe_id":"nope"}""").isError)
        }
    }

    @Test
    fun prepSessionGivesAgentsOneTimeline() {
        val s = seeded()
        val stew = Recipe(
            "stew", "Bean stew", 4.0,
            listOf(
                RecipeIngredient(beans.name, beans.id, 600.0, MeasureUnit.G, role = Role.PROTEIN),
                RecipeIngredient("Onion", null, 2.0, MeasureUnit.ITEM, prep = "diced"),
            ),
            steps = listOf(Step("Dice the onions."), Step("Cook the beans and onions in the slow cooker for 4 hours."), Step("To reheat, microwave for 2 minutes.")),
        )
        val bowl = Recipe(
            "bowl", "Roast chicken bowl", 4.0,
            listOf(
                RecipeIngredient(chicken.name, chicken.id, 600.0, MeasureUnit.G, prep = "cubed", role = Role.PROTEIN),
                RecipeIngredient("Onion", null, 1.0, MeasureUnit.ITEM, prep = "sliced"),
            ),
            steps = listOf(Step("Slice the onion."), Step("Roast the chicken and onion at 425°F for 30 minutes.")),
        )
        runBlocking {
            s.submit(admin, "recipes", listOf(Change.UpsertRecipe(stew), Change.UpsertRecipe(bowl)))
            s.submit(admin, "plan", listOf("2026-11-02", "2026-11-03").flatMap { d ->
                listOf(
                    Change.UpsertPlanEntry(PlanEntry.ofRecipe(d, "dinner", "stew", listOf(Attendee("thomas"), Attendee("ande")))),
                    Change.UpsertPlanEntry(PlanEntry.ofRecipe(d, "lunch", "bowl", listOf(Attendee("thomas")))),
                )
            })
        }
        withMcp(s) { call, _ ->
            val reply = call("prep_session", """{"recipe_ids":["stew","bowl"],"from":"2026-11-02"}""")
            assertTrue(!reply.isError, reply.text)
            val v = reply.json.jsonObject
            assertEquals(listOf("stew", "bowl"), v["recipes"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
            val onion = v["prep"]!!.jsonArray.first().jsonObject
            assertEquals("Onion", onion["food"]!!.jsonPrimitive.content)
            assertEquals(setOf("diced", "sliced"), onion["uses"]!!.jsonArray.map { it.jsonObject["prep"]!!.jsonPrimitive.content }.toSet())
            val timeline = v["timeline"]!!.jsonArray.map { it.jsonObject }
            assertTrue(timeline.any { it["passive"]!!.jsonPrimitive.content == "true" && it["text"]!!.jsonPrimitive.content.startsWith("Roast") })
            assertEquals("To reheat, microwave for 2 minutes.", v["atServing"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
            assertTrue(v["totalMinutes"]!!.jsonPrimitive.content.toInt() < v["sequentialMinutes"]!!.jsonPrimitive.content.toInt())
            assertTrue(v["gather"]!!.jsonArray.any { it.jsonObject["foodId"]?.jsonPrimitive?.content == beans.id })
            val shares = v["recipes"]!!.jsonArray.first().jsonObject["shares"]!!.jsonArray.map { it.jsonObject["personId"]!!.jsonPrimitive.content }
            assertEquals(setOf("thomas", "ande"), shares.toSet())

            assertTrue(call("prep_session", """{"recipe_ids":["nope"],"from":"2026-11-02"}""").isError)
        }
    }
}
