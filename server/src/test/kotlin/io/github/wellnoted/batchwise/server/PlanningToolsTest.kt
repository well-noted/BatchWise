package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.people.Person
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
        runBlocking { s.submit(admin, "seed", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)))) }
        return s
    }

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
}
