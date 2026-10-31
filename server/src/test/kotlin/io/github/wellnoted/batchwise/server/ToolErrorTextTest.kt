package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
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
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** User-defined storage areas over MCP: the area tools, the area argument of the inventory tools, and the applied and proposed paths. */
/** What a failed MCP tool call tells the client. */
class ToolErrorTextTest {
    private class Reply(val text: String, val isError: Boolean) {
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
    }

    private val dir = Files.createTempDirectory("bw-errors")
    private val admin = Principal.admin("phone", "phone")
    private val today = "2026-10-25"
    private val clock = Clock.fixed(Instant.parse("${today}T12:00:00Z"), ZoneOffset.UTC)

    private val beans = Food("food:beans", "Black beans, cooked", Nutrients(kcal = 130.0, proteinG = 8.9, fatG = 0.5, carbsTotalG = 23.7), defaultRole = Role.PROTEIN)
    private val stewRecipe = Recipe(
        "stew", "Test stew", 4.0, listOf(RecipeIngredient("Black beans", beans.id, 400.0, MeasureUnit.G, role = Role.PROTEIN)),
        tags = setOf("meal:main"), storage = Storage(freezable = true, fridgeDays = 3),
    )

    private fun seeded(scopes: List<String> = listOf("all=direct")): BatchWiseService {
        val store = FileStore(dir)
        runBlocking { store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(scopes), createdAt = "t")) } }
        val s = BatchWiseService(store, clock = clock)
        runBlocking {
            s.submit(admin, "seed", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertFood(beans), Change.UpsertRecipe(stewRecipe)))
        }
        return s
    }

    private fun withServer(s: BatchWiseService, block: suspend (call: suspend (tool: String, args: String) -> Reply) -> Unit) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(s, config, PageFetcher(), assistant = null) }
            block { tool, args ->
                val body = client.post("/mcp") {
                    bearerAuth("bw_agent")
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }.bodyAsText().let { Json.parseToJsonElement(it).jsonObject }
                val res = body["result"]?.jsonObject
                if (res == null) Reply(body["error"].toString(), true)
                else Reply(res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content, res["isError"]?.jsonPrimitive?.content == "true")
            }
        }
    }

    private fun BatchWiseService.item(id: String) = snapshot.data.inventory.first { it.id == id }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content
    private fun Reply.areaIds() = json.jsonArray.map { it.jsonObject.str("id") }

    private fun stock(s: BatchWiseService, vararg items: InventoryItem) = runBlocking {
        s.submit(admin, "stock", items.map { Change.UpsertInventoryItem(it) })
    }

    private fun failing(t: Throwable, block: suspend (call: suspend (tool: String, args: String) -> Reply) -> Unit) {
        io.github.wellnoted.batchwise.server.mcp.BatchWiseMcp.testHook = { if (it == "get_household") throw t }
        try { withServer(seeded(), block) } finally { io.github.wellnoted.batchwise.server.mcp.BatchWiseMcp.testHook = null }
    }

    @Test
    fun aThrownExceptionNamesItsTypeAndMessage() = failing(IllegalStateException("no portions")) { call ->
        val r = call("get_household", "{}")
        assertTrue(r.isError)
        assertEquals("Error: IllegalStateException: no portions", r.text)
    }

    @Test
    fun anExceptionWithoutAMessageShowsTheTypeAlone() = failing(IllegalStateException()) { call ->
        val r = call("get_household", "{}")
        assertTrue(r.isError)
        assertEquals("Error: IllegalStateException", r.text)
    }

    @Test
    fun aCauseThatDiffersIsNamed() = failing(RuntimeException("save failed", java.io.IOException("disk full"))) { call ->
        val r = call("get_household", "{}")
        assertTrue(r.isError)
        assertEquals("Error: RuntimeException: save failed (caused by IOException: disk full)", r.text)
    }

    @Test
    fun aLinkageFailureBecomesAToolErrorWithARestartHint() = failing(NoClassDefFoundError("io/github/x/InventoryMatching")) { call ->
        val r = call("get_household", "{}")
        assertTrue(r.isError)
        assertTrue(r.text.startsWith("Error: NoClassDefFoundError: io/github/x/InventoryMatching"), r.text)
        assertTrue(r.text.endsWith("restart the server"), r.text)
        assertTrue(call("get_household", "{}").isError)
    }

    @Test
    fun badArgumentsKeepTheirOwnText() = withServer(seeded()) { call ->
        val r = call("get_recipe", "{}")
        assertTrue(r.isError)
        assertTrue(!r.text.contains("ToolInputException"), r.text)
    }
}
