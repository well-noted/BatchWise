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
import io.github.wellnoted.batchwise.core.shopping.Product
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The Walmart cart links carry the number of packages the list needs, not one of each. */
class WalmartCartQuantitiesTest {
    private class Reply(val text: String, val isError: Boolean) {
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
    }

    private val dir = Files.createTempDirectory("bw-walmart-qty")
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


    private fun Reply.lines() = obj["lines"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    private fun withProducts(vararg p: Product): BatchWiseService {
        val s = seeded()
        runBlocking { s.submit(admin, "map", p.map { Change.UpsertProduct(it) }) }
        return s
    }

    @Test
    fun linksCarryPackageCountsAndFlagWhatItCannotCount() {
        val s = withProducts(
            Product(beans.id, "walmart", "Black beans 500 g", Quantity(500.0, MeasureUnit.G), sku = "111111"),
            Product("food:odd", "walmart", "Odd thing", Quantity(1.0, MeasureUnit.CAN), sku = "333333"),
        )
        runBlocking { s.submit(admin, "food", listOf(Change.UpsertFood(Food("food:odd", "Odd thing", Nutrients(kcal = 100.0), defaultRole = Role.PROTEIN)))) }
        withServer(s) { call ->
            call("add_to_list", """{"items":[{"name":"Black beans","food_id":"food:beans","quantity":1100,"unit":"G"},{"name":"Odd thing","food_id":"food:odd","quantity":900,"unit":"G"}]}""")
            val r = call("walmart_cart_links", """{"from":"$today","mark_pushed":false}""")
            assertTrue(!r.isError, r.text)
            val lines = r.lines().associateBy { it.str("sku") }
            assertEquals("3", lines.getValue("111111").str("quantity"), "1100 g in 500 g packs is 3")
            assertEquals(null, lines.getValue("111111").str("quantity_uncertain"))
            assertEquals("1", lines.getValue("333333").str("quantity"))
            assertTrue(lines.getValue("333333").str("quantity_uncertain") != null, r.text)
            val url = r.obj["urls"]!!.jsonArray.single().jsonPrimitive.content
            assertTrue("111111|3" in url && "333333|1" in url, url)

            val over = call("walmart_cart_links", """{"from":"$today","mark_pushed":false,"quantities":{"food:beans":5,"Odd thing":2}}""")
            val ol = over.lines().associateBy { it.str("sku") }
            assertEquals("5", ol.getValue("111111").str("quantity"))
            assertEquals("2", ol.getValue("333333").str("quantity"))
            assertEquals(null, ol.getValue("333333").str("quantity_uncertain"))
            assertTrue(call("walmart_cart_links", """{"from":"$today","quantities":{"food:beans":"many"}}""").isError)
        }
    }
}
