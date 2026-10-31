package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ItemCategoriesTest {
    private val agent = Tokens.generate()
    private val principal = Principal.admin("phone", "phone")
    private val json = Json { ignoreUnknownKeys = true }

    private fun setup(): Pair<java.nio.file.Path, BatchWiseService> {
        val dir = Files.createTempDirectory("bw-categories")
        val store = FileStore(dir)
        runBlocking {
            store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash(agent), Tokens.parseScopes(listOf("all=direct")), createdAt = "t")) }
        }
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(
                principal, "Stock",
                listOf(
                    Change.UpsertInventoryItem(InventoryItem("tofu1", "Tofu")),
                    Change.UpsertInventoryItem(InventoryItem("gin1", "Bombay Sapphire gin")),
                    Change.UpsertInventoryItem(InventoryItem("mystery", "Zzyzx")),
                ),
            )
        }
        return dir to service
    }

    private suspend fun HttpClient.tool(name: String, args: String): Pair<Boolean, String> {
        val body = post("/mcp") {
            bearerAuth(agent)
            contentType(ContentType.Application.Json)
            header("Accept", "application/json, text/event-stream")
            header("Host", "localhost")
            setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}""")
        }.bodyAsText().let { json.parseToJsonElement(it).jsonObject }
        val res = body["result"]!!.jsonObject
        return (res["isError"]?.jsonPrimitive?.content == "true") to res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
    }

    private suspend fun HttpClient.inventory(): Map<String, JsonObject> =
        json.parseToJsonElement(tool("get_inventory", "{}").second).jsonArray.map { it.jsonObject }.associateBy { it["id"]!!.jsonPrimitive.content }

    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    @Test
    fun getInventoryNamesTheCategoryAndSetItemCategoryChangesIt() {
        val (dir, service) = setup()
        testApplication {
            application {
                batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher(allowPrivate = true), assistant = null)
            }
            val before = client.inventory()
            assertEquals("DELI", before["tofu1"]!!.str("category"))
            assertEquals("name", before["tofu1"]!!.str("categorySource"))
            assertEquals("Deli and prepared", before["tofu1"]!!.str("categoryLabel"))
            assertEquals("ALCOHOL", before["gin1"]!!.str("category"))
            assertEquals("OTHER", before["mystery"]!!.str("category"))
            assertEquals("default", before["mystery"]!!.str("categorySource"))

            val listed = json.parseToJsonElement(client.tool("list_categories", "{}").second).jsonObject["categories"]!!.jsonArray
            assertEquals(18, listed.size)
            assertEquals("PRODUCE", listed.first().jsonObject.str("id"))
            assertEquals("OTHER", listed.last().jsonObject.str("id"))

            val (error, text) = client.tool("set_item_category", """{"item_id":"tofu1","category":"asian"}""")
            assertTrue(!error, text)
            assertTrue(text.contains("applied"), text)
            val after = client.inventory()
            assertEquals("ASIAN", after["tofu1"]!!.str("category"))
            assertEquals("override", after["tofu1"]!!.str("categorySource"))
            assertEquals("ALCOHOL", after["gin1"]!!.str("category"), "other items are untouched")
            assertEquals(mapOf("item:tofu1" to "ASIAN"), service.snapshot.data.itemCategories)

            assertTrue(client.tool("set_item_category", """{"item_id":"tofu1","clear":true}""").second.contains("applied"))
            assertEquals("DELI", client.inventory()["tofu1"]!!.str("category"))
            assertEquals(emptyMap(), service.snapshot.data.itemCategories)

            assertTrue(client.tool("set_item_category", """{"item_id":"tofu1","category":"FANCY"}""").first, "an unknown category is refused")
            assertTrue(client.tool("set_item_category", """{"item_id":"tofu1"}""").first, "a category or clear is required")
            assertTrue(client.tool("set_item_category", """{"category":"ASIAN"}""").first, "a target is required")
            assertTrue(client.tool("set_item_category", """{"item_id":"tofu1","food_id":"x","category":"ASIAN"}""").first, "one target only")
        }
    }
}
