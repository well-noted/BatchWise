package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.importing.appexport.AppExportImporter
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.interchange.BatchWiseJson
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerTest {
    private val adminToken = Tokens.generate()
    private val agentToken = Tokens.generate()
    private val readerToken = Tokens.generate()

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

    private fun setup(dir: java.nio.file.Path): FileStore {
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens {
                listOf(
                    TokenRecord("admin", "phone", Tokens.hash(adminToken), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t"),
                    TokenRecord("agent", "claude", Tokens.hash(agentToken), Tokens.parseScopes(listOf("all=propose", "inventory=direct")), createdAt = "t"),
                    TokenRecord("reader", "reader", Tokens.hash(readerToken), Tokens.parseScopes(listOf("all=read")), createdAt = "t"),
                )
            }
            BatchWiseService(store).submit(
                Principal.admin("setup", "setup"), "seed",
                listOf(
                    Change.UpsertFood(chicken), Change.UpsertFood(rice), Change.UpsertRecipe(bowl),
                    Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                    Change.UpsertProduct(Product("chicken", "walmart", "Chicken breast 2.5 lb", Quantity(2.5, MeasureUnit.LB), sku = "123456789")),
                ),
            )
        }
        return store
    }

    private fun withServer(block: suspend ApplicationTestBuilder.(FileStore) -> Unit) {
        val dir = Files.createTempDirectory("bw-test")
        val store = setup(dir)
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString()))
        testApplication {
            application { batchWiseModule(BatchWiseService(store), config, PageFetcher()) }
            block(store)
        }
    }

    private suspend fun HttpClient.mcp(token: String, method: String, params: String = "{}", id: Int = 1, path: String = "/mcp"): JsonObject {
        val r = post(path) {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            header("Accept", "application/json, text/event-stream")
            header("MCP-Protocol-Version", "2025-06-18")
            header("Host", "localhost") // the test client sends none, and MCP's DNS-rebinding check requires one
            setBody("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""")
        }
        val text = r.bodyAsText()
        assertEquals(HttpStatusCode.OK, r.status, text)
        // A whole JSON body with its length, so proxies don't wait on an open stream.
        assertEquals(text.toByteArray().size.toString(), r.headers[HttpHeaders.ContentLength], "Content-Length")
        assertEquals(null, r.headers[HttpHeaders.TransferEncoding])
        return Json.parseToJsonElement(text).jsonObject
    }

    private suspend fun HttpClient.toolNames(token: String, path: String = "/mcp") =
        mcp(token, "tools/list", path = path)["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    private suspend fun HttpClient.tool(token: String, name: String, args: String): String {
        val res = mcp(token, "tools/call", """{"name":"$name","arguments":$args}""")
        val result = res["result"]?.jsonObject ?: error("no result: $res")
        val text = result["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
        assertFalse(result["isError"]?.jsonPrimitive?.content == "true", text)
        return text
    }

    @Test
    fun healthIsPublicEverythingElseNeedsAToken() = withServer {
        assertEquals(HttpStatusCode.OK, client.get("/api/health").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/recipes").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/recipes") { bearerAuth("bw_wrong") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/mcp") { setBody("{}") }.status)
        assertTrue(client.get("/api/recipes?q=chicken") { bearerAuth(readerToken) }.bodyAsText().contains("Chicken Rice Bowl"))
    }

    @Test
    fun agentWritesBecomeProposalsUntilApproved() = withServer {
        val entry = """{"id":"x","date":"2026-10-19","occasionId":"dinner","source":{"kind":"recipe","recipeId":"bowl"},"attendees":[{"personId":"thomas"}]}"""
        val r = client.put("/api/plan/e1") { bearerAuth(agentToken); setBody(entry) }
        val body = r.bodyAsText()
        assertTrue(body.contains("\"proposed\""), body)
        val proposalId = Json.parseToJsonElement(body).jsonObject["proposalId"]!!.jsonPrimitive.content
        assertTrue(client.get("/api/plan?from=2026-10-19") { bearerAuth(adminToken) }.bodyAsText().trim() == "[]")

        // Agents can't approve their own proposals.
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/proposals/$proposalId/approve") { bearerAuth(agentToken) }.status)
        assertEquals(HttpStatusCode.OK, client.post("/api/proposals/$proposalId/approve") { bearerAuth(adminToken) }.status)
        assertTrue(client.get("/api/plan?from=2026-10-19") { bearerAuth(adminToken) }.bodyAsText().contains("\"e1\""))

        // Read-only tokens can't propose anything.
        assertEquals(HttpStatusCode.Forbidden, client.put("/api/plan/e2") { bearerAuth(readerToken); setBody(entry) }.status)

        val list = client.get("/api/shopping-list?from=2026-10-13&to=2026-10-19") { bearerAuth(adminToken) }.bodyAsText()
        assertTrue(list.contains("Chicken breast") && list.contains("1 × Chicken breast 2.5 lb"), list)
        val cart = client.get("/api/carts/walmart?from=2026-10-19") { bearerAuth(adminToken) }.bodyAsText()
        assertTrue(cart.contains("addToCart?items=123456789|1"), cart)
        // Walmart adds to the existing cart, so a second send of the same list adds nothing.
        val again = client.get("/api/carts/walmart?from=2026-10-19") { bearerAuth(adminToken) }
        assertEquals(HttpStatusCode.UnprocessableEntity, again.status, again.bodyAsText())
        assertTrue(client.get("/api/carts/walmart?from=2026-10-19&reset=true") { bearerAuth(adminToken) }.bodyAsText().contains("123456789|1"))

        val audit = client.get("/api/audit") { bearerAuth(adminToken) }.bodyAsText()
        assertTrue(audit.contains("claude") && audit.contains(proposalId), audit)
    }

    @Test
    fun mcpToolsAreScopedAndWork() = withServer { store ->
        val init = client.mcp(agentToken, "initialize", """{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}""")
        assertEquals("batchwise", init["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val agentTools = client.mcp(agentToken, "tools/list", id = 2)["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertTrue("set_meal" in agentTools && "update_inventory" in agentTools)
        val readerTools = client.mcp(readerToken, "tools/list", id = 3)["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertTrue("search_recipes" in readerTools)
        assertFalse("set_meal" in readerTools, "read-only tokens don't see write tools")

        val portions = client.tool(agentToken, "get_recipe", """{"id":"bowl","people":["thomas"],"date":"2026-10-19","occasion":"dinner"}""")
        assertTrue(portions.contains("\"targetKcal\": 660"), portions)

        // Inventory is direct for this agent; plan changes are proposals.
        assertTrue(client.tool(agentToken, "update_inventory", """{"items":[{"name":"Rice","food_id":"rice","amount":500,"unit":"g","location":"pantry"}]}""").contains("applied"))
        assertEquals(1, store.snapshot.data.inventory.size)
        val swap = client.tool(agentToken, "set_meal", """{"date":"2026-10-19","occasion":"lunch","people":["thomas"],"external_name":"McDonald's","kcal":900}""")
        assertTrue(swap.contains("proposed"), swap)
        assertTrue(client.tool(agentToken, "list_my_proposals", "{}").contains("pending"))
    }

    @Test
    fun mcpServesParallelRequestsFromOneToolList() = withServer {
        val lists = coroutineScope { (1..20).map { async { client.toolNames(if (it % 2 == 0) agentToken else readerToken) } }.awaitAll() }
        assertEquals(1, lists.filterIndexed { i, _ -> i % 2 == 1 }.toSet().size, "every agent request sees the same tools")
        assertEquals(1, lists.filterIndexed { i, _ -> i % 2 == 0 }.toSet().size, "every reader request sees the same tools")
        assertTrue(lists[1].size > lists[0].size)

        // Scopes hide write tools from tools/call too, not just from the list.
        val denied = client.mcp(readerToken, "tools/call", """{"name":"set_meal","arguments":{}}""")["result"]!!.jsonObject
        assertEquals("true", denied["isError"]!!.jsonPrimitive.content)
        assertTrue(denied.toString().contains("not found"), denied.toString())

        val r = client.get("/mcp") { bearerAuth(agentToken); header("Host", "localhost") }
        assertEquals(HttpStatusCode.MethodNotAllowed, r.status)
        assertEquals("POST", r.headers[HttpHeaders.Allow])
    }

    @Test
    fun mobileMcpServesTheSmallerSet() = withServer {
        val mobile = client.toolNames(agentToken, "/mcp/mobile")
        assertEquals(io.github.wellnoted.batchwise.server.mcp.BatchWiseMcp.MOBILE_TOOLS, mobile.toSet())
        assertTrue(client.toolNames(agentToken).size > mobile.size)
        val outside = client.mcp(agentToken, "tools/call", """{"name":"add_store","arguments":{"name":"X"}}""", path = "/mcp/mobile")["result"]!!.jsonObject
        assertEquals("true", outside["isError"]!!.jsonPrimitive.content)
        assertTrue(client.mcp(agentToken, "tools/call", """{"name":"get_household","arguments":{}}""", path = "/mcp/mobile").toString().contains("thomas"))
        // Read-only tokens still only see what they can read.
        assertFalse("set_meal" in client.toolNames(readerToken, "/mcp/mobile"))
    }

    @Test
    fun mcpToolsCanBeLimitedByConfig() {
        val dir = Files.createTempDirectory("bw-test")
        val store = setup(dir)
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_MCP_TOOLS" to "add_store, mobile, no_such_tool"))
        testApplication {
            application { batchWiseModule(BatchWiseService(store), config, PageFetcher()) }
            assertEquals(io.github.wellnoted.batchwise.server.mcp.BatchWiseMcp.MOBILE_TOOLS + "add_store", client.toolNames(agentToken).toSet())
        }
    }

    @Test
    fun libraryRoundTripsThroughImportAndExport() = withServer {
        val doc = BatchWiseJson.encode(BatchWiseDocument(recipes = listOf(bowl.copy(id = "bowl2", title = "Second Bowl"))))
        assertTrue(client.post("/api/library/import") { bearerAuth(adminToken); setBody(doc) }.bodyAsText().contains("applied"))
        val exported = BatchWiseJson.decode(client.get("/api/library/export") { bearerAuth(adminToken) }.bodyAsText())
        assertEquals(setOf("bowl", "bowl2"), exported.recipes.map { it.id }.toSet())
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/library/export") { bearerAuth(agentToken) }.status)
    }

    @Test
    fun appExportUploadImports() = withServer { store ->
        val export = """[{"id":5,"title":"Test Oats","servings":1,"nutrition_batch":{"calories":1320},"ingredients":[{"ingredient":"Oats","quantity":160,"unit":"g"}],"steps":["Mix."]}]"""
        val r: HttpResponse = client.post("/api/import/app-export") { bearerAuth(adminToken); setBody(export) }
        val body = r.bodyAsText()
        assertTrue(body.contains("\"imported\": 1"), body)
        // One serving = Thomas's dinner (660 kcal at 2,200/day), so a 1,320 kcal batch is 2 servings.
        assertEquals(2.0, store.snapshot.library.recipes.first { it.id == AppExportImporter.ID_PREFIX + "5" }.servings)
    }

    @Test
    fun fetcherRefusesPrivateNetworks() {
        listOf("127.0.0.1", "10.1.2.3", "192.168.1.10", "172.16.0.5", "100.101.102.103", "169.254.1.1", "::1", "fd12::1").forEach {
            assertTrue(PageFetcher.isPrivate(InetAddress.getByName(it)), it)
        }
        listOf("8.8.8.8", "100.128.0.1", "2606:4700::1111").forEach { assertFalse(PageFetcher.isPrivate(InetAddress.getByName(it)), it) }
        assertFailsWith<io.github.wellnoted.batchwise.server.web.FetchRefusedException> {
            runBlocking { PageFetcher().use { it.fetch("http://127.0.0.1:1/recipe") } }
        }
    }
}
