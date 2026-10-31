package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.cart.UnitPriceUnit
import io.github.wellnoted.batchwise.core.cart.WalmartIoAuth
import io.github.wellnoted.batchwise.core.cart.WalmartIoItems
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.SyncBatch
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.prices.PriceProviderException
import io.github.wellnoted.batchwise.server.prices.WalmartIoProvider
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.contentType
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header as requestHeader
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Invented catalog entries in the Walmart.io affiliate response shape. */
private val SEARCH_BODY = """
{"query":"eggs","totalResults":3,"items":[
  {"itemId":100000001,"name":"Great Value Large White Eggs, 18 Count","salePrice":3.6,"brandName":"Great Value","stock":"Available","productTrackingUrl":"https://goto.walmart.com/track"},
  {"itemId":100000002,"name":"Farmhouse Organic Brown Eggs, 12 Count","salePrice":5.4,"brandName":"Farmhouse","size":"12 ct","stock":"Not available"},
  {"itemId":100000003,"name":"Mystery Eggs","msrp":2.0},
  {"name":"No id, skipped"}
]}
"""

class ProductsTest {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val seen = mutableListOf<Map<String, String?>>()
    private var stub: EmbeddedServer<*, *>? = null

    private fun verifies(pub: PublicKey, consumer: String, ts: String, version: String, sig: String) =
        Signature.getInstance("SHA256withRSA").run {
            initVerify(pub); update(WalmartIoAuth.canonical(consumer, ts.toLong(), version).toByteArray())
            verify(Base64.getDecoder().decode(sig))
        }

    /** A stand-in for Walmart.io that rejects requests whose signature doesn't verify against the uploaded public key. */
    private fun startStub(): String {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                get("{...}") {
                    val h = listOf("WM_CONSUMER.ID", "WM_CONSUMER.INTIMESTAMP", "WM_SEC.KEY_VERSION", "WM_SEC.AUTH_SIGNATURE").associateWith { call.request.requestHeader(it) }
                    synchronized(seen) { seen += h + ("path" to call.request.path()) + ("query" to call.request.queryParameters["query"]) + ("ids" to call.request.queryParameters["ids"]) }
                    if (h.values.any { it == null } || !verifies(keys.public, h["WM_CONSUMER.ID"]!!, h["WM_CONSUMER.INTIMESTAMP"]!!, h["WM_SEC.KEY_VERSION"]!!, h["WM_SEC.AUTH_SIGNATURE"]!!)) {
                        call.respondText("""{"errors":[{"code":401,"message":"bad signature"}]}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                    } else {
                        call.respondText(SEARCH_BODY, ContentType.Application.Json)
                    }
                }
            }
        }.start(wait = false)
        stub = server
        val port = runBlocking { server.engine.resolvedConnectors().single().port }
        return "http://127.0.0.1:$port"
    }

    @AfterTest
    fun stop() {
        stub?.stop(100, 500)
    }

    @Test
    fun providerSignsRequestsAndParsesQuotes() = runBlocking<Unit> {
        val provider = WalmartIoProvider("consumer-1", "1", keys.private, publisherId = "pub-9", baseUrl = startStub())
        val quotes = provider.search("eggs", 5)
        val call = seen.single()
        assertEquals("consumer-1", call["WM_CONSUMER.ID"])
        assertEquals(WalmartIoItems.SEARCH_PATH, call["path"])
        assertEquals("eggs", call["query"])

        assertEquals(listOf("100000001", "100000002", "100000003"), quotes.map { it.sku })
        val gv = quotes[0]
        assertTrue(gv.storeBrand)
        assertEquals(360L, gv.priceCents)
        assertEquals(18.0, gv.packageQuantity!!.amount)
        assertEquals(20.0, gv.unitPriceCents!!, 1e-9)
        assertEquals(UnitPriceUnit.COUNT, gv.unitPriceUnit)
        assertEquals("https://www.walmart.com/ip/100000001", gv.url)
        assertEquals(false, quotes[1].available)
        assertEquals(200L, quotes[2].priceCents) // falls back to MSRP
        assertNull(quotes[2].packageQuantity)

        provider.quotes((1..25).map { "${2000 + it}" })
        assertEquals(listOf(20, 5), seen.drop(1).map { it["ids"]!!.split(',').size }) // chunked to the API's limit
        assertTrue(provider.toString().contains("consumer-1") && !provider.toString().contains("PRIVATE"))
    }

    @Test
    fun wrongKeyIsRejected() = runBlocking<Unit> {
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val provider = WalmartIoProvider("consumer-1", "1", other.private, baseUrl = startStub())
        val e = assertFailsWith<PriceProviderException> { provider.search("eggs", 5) }
        assertTrue(e.message!!.contains("401"))
    }

    @Test
    fun readsPkcs8AndPkcs1PemKeys() {
        val pkcs8 = keys.private.encoded
        fun pem(label: String, der: ByteArray) =
            "-----BEGIN $label-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $label-----\n"
        // A PKCS#1 key is the OCTET STRING inside PKCS#8 (after the 26-byte header for a 2048-bit key).
        val pkcs1 = pkcs8.copyOfRange(26, pkcs8.size)
        assertEquals(keys.private, WalmartIoProvider.parsePem(pem("PRIVATE KEY", pkcs8)))
        assertEquals(keys.private, WalmartIoProvider.parsePem(pem("RSA PRIVATE KEY", pkcs1)))
        assertFailsWith<IllegalArgumentException> { WalmartIoProvider.parsePem("-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----") }
    }

    private val admin = Principal.admin("phone", "phone")
    private val agent = Principal("agent", "claude", Tokens.parseScopes(listOf("all=propose", "lists=propose")), admin = false)

    private suspend fun seeded(providers: Map<String, io.github.wellnoted.batchwise.core.cart.PriceProvider> = emptyMap()): BatchWiseService {
        val s = BatchWiseService(FileStore(Files.createTempDirectory("bw-products")), priceProviders = providers)
        val eggs = Food("eggs", "Eggs", Nutrients(kcal = 143.0), unitWeightsG = mapOf("item" to 50.0))
        val salt = Food("salt", "Salt", Nutrients(), densityGPerMl = 1.2)
        val rice = Food("rice", "Rice", Nutrients(kcal = 130.0))
        s.submit(
            admin, "seed",
            listOf(
                Change.UpsertFood(eggs), Change.UpsertFood(salt), Change.UpsertFood(rice),
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertRecipe(Recipe("omelette", "Omelette", 1.0, listOf(
                    RecipeIngredient("Eggs", "eggs", 3.0, MeasureUnit.ITEM, role = Role.PROTEIN),
                    RecipeIngredient("Salt", "salt", 0.25, MeasureUnit.TSP),
                ))),
                Change.UpsertRecipe(Recipe("egg-rice", "Egg rice", 1.0, listOf(
                    RecipeIngredient("Eggs", "eggs", 2.0, MeasureUnit.ITEM, role = Role.PROTEIN),
                    RecipeIngredient("Rice", "rice", 200.0, MeasureUnit.G, role = Role.CARB),
                ))),
                Change.UpsertPlanEntry(PlanEntry("p1", "2026-10-21", "breakfast", MealSource.FromRecipe("omelette"), listOf(Attendee("thomas")))),
            ),
        )
        return s
    }

    /** Calls an MCP tool over HTTP against an in-process server, returning the tool's text result. */
    private fun withMcp(s: BatchWiseService, block: suspend (call: suspend (token: String, tool: String, args: String) -> String) -> Unit) {
        val dir = Files.createTempDirectory("bw-mcp")
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        runBlocking {
            s.store.updateTokens {
                it + io.github.wellnoted.batchwise.server.auth.TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(listOf("all=propose")), createdAt = "t")
            }
        }
        io.ktor.server.testing.testApplication {
            application { batchWiseModule(s, config, PageFetcher()) }
            block { token, tool, args ->
                val r = client.post("/mcp") {
                    bearerAuth(token)
                    contentType(ContentType.Application.Json)
                    header("Accept", "application/json, text/event-stream")
                    header("Host", "localhost")
                    setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""")
                }
                val res = kotlinx.serialization.json.Json.parseToJsonElement(r.bodyAsText()).jsonObject["result"]!!.jsonObject
                res["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
            }
        }
    }

    @Test
    fun mcpSearchMapAndMatchTools() {
        val provider = WalmartIoProvider("consumer-1", "1", keys.private, baseUrl = startStub())
        val s = runBlocking { seeded(mapOf("walmart" to provider)) }
        withMcp(s) { call ->
            val found = call("bw_agent", "search_products", """{"query":"eggs","sort":"unit_price"}""")
            assertTrue(found.contains("\"storeBrand\": true") && found.contains("\"unitPriceUnit\": \"count\""), found)
            assertTrue(found.indexOf("100000001") < found.indexOf("100000002"), "cheapest per egg first")

            val unmapped = call("bw_agent", "list_unmapped_foods", "{}")
            assertTrue(unmapped.contains("\"eggs\"") && unmapped.contains("\"recipes\": 2"), unmapped)

            val mapped = call("bw_agent", "map_products", """{"items":[
                {"food_id":"eggs","product":"https://www.walmart.com/ip/Great-Value-Eggs/100000001","name":"Great Value Large White Eggs, 18 Count","package_amount":18,"package_unit":"ITEM","price_cents":360},
                {"food_id":"salt","store_id":"home"}]}""")
            assertTrue(mapped.contains("proposed"), mapped)
            assertEquals(1, s.store.proposals.size, "two mappings, one approval")
            s.decide(admin, s.store.proposals.single().id, true)
            assertEquals(360L, s.snapshot.data.household.products.first { it.foodId == "eggs" }.priceCents)
            assertEquals(listOf("rice"), s.unmappedFoods().map { it.foodId })

            val bad = call("bw_agent", "map_product", """{"food_id":"rice","product":"not a link","name":"x","package_amount":1,"package_unit":"LB"}""")
            assertTrue(bad.startsWith("Error") && bad.contains("Walmart item id"), bad)

            // Without a provider the tool says how to proceed instead.
            val noSearch = runBlocking { seeded() }
            withMcp(noSearch) { call2 ->
                val msg = call2("bw_agent", "search_products", """{"query":"eggs"}""")
                assertTrue(msg.startsWith("Error") && msg.contains("Browse"), msg)
            }
        }
    }

    @Test
    fun searchProductsReportsUnitPriceStockAndStaleness() {
        val provider = WalmartIoProvider("consumer-1", "1", keys.private, baseUrl = startStub())
        val s = runBlocking {
            seeded(mapOf("walmart" to provider)).also {
                // A price recorded long ago for eggs, and a recent one.
                it.submit(admin, "map", listOf(
                    Change.UpsertProduct(io.github.wellnoted.batchwise.core.shopping.Product("eggs", "walmart", "Farmhouse Organic Brown Eggs, 12 Count", io.github.wellnoted.batchwise.core.units.Quantity(12.0, MeasureUnit.ITEM), sku = "9", priceCents = 480, priceSeen = "2020-01-01")),
                ))
            }
        }
        withMcp(s) { call ->
            fun parse(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text)
            // Default call: still an array in relevance order, now with the new fields.
            val plain = parse(call("bw_agent", "search_products", """{"query":"eggs"}""")).jsonArray
            assertEquals(listOf("100000001", "100000002", "100000003"), plain.map { it.jsonObject["sku"]!!.jsonPrimitive.content })
            val first = plain[0].jsonObject
            assertEquals("18", first["size"]!!.jsonObject["text"]!!.jsonPrimitive.content.substringBefore(' '))
            assertEquals("count", first["unitPrice"]!!.jsonObject["unit"]!!.jsonPrimitive.content)
            assertEquals(20.0, first["unitPrice"]!!.jsonObject["valueCents"]!!.jsonPrimitive.content.toDouble(), 1e-9)
            assertEquals("true", first["inStock"]!!.jsonPrimitive.content)
            assertEquals(s.today(), first["priceRecordedAt"]!!.jsonPrimitive.content)
            assertEquals("false", first["stale"]!!.jsonPrimitive.content)
            assertEquals("false", plain[1].jsonObject["inStock"]!!.jsonPrimitive.content)
            val mystery = plain[2].jsonObject // no recognisable size
            assertEquals("JsonNull", mystery["unitPrice"]!!::class.simpleName)
            assertTrue(mystery["unitPriceNote"]!!.jsonPrimitive.content.contains("not recognised"))

            val sorted = parse(call("bw_agent", "search_products", """{"query":"eggs","sort":"unit_price"}""")).jsonArray
            assertEquals(listOf("100000001", "100000002", "100000003"), sorted.map { it.jsonObject["sku"]!!.jsonPrimitive.content }) // unpriced last

            // Grouping: the Farmhouse 12 ct from search and the recorded one share a line; the store brand has its own.
            val grouped = parse(call("bw_agent", "search_products", """{"query":"eggs","group_sizes":true,"food_id":"eggs","units":"metric"}""")).jsonObject["groups"]!!.jsonArray
            val farm = grouped.map { it.jsonObject }.single { it["line"]!!.jsonPrimitive.content.startsWith("farmhouse") }
            val sizes = farm["sizes"]!!.jsonArray.map { it.jsonObject }
            assertEquals(listOf("recorded", "live"), sizes.map { it["source"]!!.jsonPrimitive.content }) // 40 c each recorded, 45 c each live
            assertEquals("2020-01-01", sizes[0]["priceRecordedAt"]!!.jsonPrimitive.content)
            assertEquals("true", sizes[0]["stale"]!!.jsonPrimitive.content)
            assertEquals("false", sizes[1]["stale"]!!.jsonPrimitive.content)
            assertEquals("true", sizes[0]["bestValue"]!!.jsonPrimitive.content)
            assertEquals("false", sizes[1]["bestValue"]!!.jsonPrimitive.content)
            assertEquals("9", farm["bestValueSku"]!!.jsonPrimitive.content)
            assertEquals("$0.40/count", sizes[0]["unitPrice"]!!.jsonObject["text"]!!.jsonPrimitive.content)
            assertTrue(grouped.any { it.jsonObject["line"]!!.jsonPrimitive.content == "great value large white eggs" })
        }
    }

    @Test
    fun unmappedFoodsHomeStaplesAndBatchMapping() = runBlocking<Unit> {
        val s = seeded()
        assertEquals(listOf("eggs" to 2, "rice" to 1, "salt" to 1), s.unmappedFoods().map { it.foodId to it.recipes })
        assertEquals(setOf("eggs", "salt"), s.unmappedFoods("2026-10-21").map { it.foodId }.toSet()) // only the planned omelette

        // Salt is always at home; eggs and rice map to Walmart in one go.
        s.submit(agent, "x", listOf(Change.RouteFood("salt", "home"))).let { assertEquals("proposed", it.status); s.decide(admin, it.proposalId!!, true) }
        assertEquals(setOf("eggs", "rice"), s.unmappedFoods().map { it.foodId }.toSet())
        val list = s.shoppingList("2026-10-21", "2026-10-21")
        assertEquals(listOf("Salt"), list.list.onHand)
        assertTrue(list.list.items.none { it.foodId == "salt" })
    }

    @Test
    fun mapProductStoresPriceAndRoundTripsThroughSync() = runBlocking<Unit> {
        val s = seeded()
        val e = s.submit(admin, "map", listOf(Change.UpsertProduct(io.github.wellnoted.batchwise.core.shopping.Product(
            "eggs", "walmart", "Great Value Large White Eggs, 18 Count",
            io.github.wellnoted.batchwise.core.units.Quantity(18.0, MeasureUnit.ITEM), sku = "100000001", priceCents = 360,
        ))))
        assertEquals(360L, s.snapshot.data.household.products.single().priceCents)
        // A phone's snapshot and the change feed carry the price.
        assertEquals(360L, s.syncSnapshot(admin).data.household.products.single().priceCents)
        val event = s.syncChanges(admin, e.seq!! - 1, 10).events.single()
        assertEquals(360L, (event.changes.single() as Change.UpsertProduct).product.priceCents)

        // A batch from a phone commits as consecutive events in one write.
        val pushed = s.syncPush(admin, SyncPush("phone", e.seq!!, listOf(
            SyncBatch("a", "2026-10-21T10:00:00Z", listOf(Change.RouteFood("rice", "hmart"))),
            SyncBatch("b", "2026-10-21T10:00:01Z", listOf(Change.RouteFood("salt", "home"))),
            SyncBatch("c", "2026-10-21T10:00:02Z", listOf(Change.RouteFood("eggs", "walmart"))),
        )))
        assertEquals(listOf(e.seq!! + 1, e.seq!! + 2, e.seq!! + 3), pushed.applied)
        assertEquals(mapOf("rice" to "hmart", "salt" to "home", "eggs" to "walmart"), s.snapshot.data.household.routing.byFood)
        // And it survives a restart.
        assertEquals(e.seq!! + 3, s.store.lastSeq)
    }

    @Test
    fun noProviderMeansAClearError() = runBlocking<Unit> {
        val e = assertFailsWith<NotFoundException> { seeded().priceProvider("walmart") }
        assertTrue(e.message!!.contains("map_product"))
    }

    @Test
    fun batchConfirmsAreOneProposal() = runBlocking<Unit> {
        val s = seeded()
        s.submit(admin, "raw", listOf(Change.UpsertRecipe(Recipe("r", "Raw", 1.0, listOf(
            RecipeIngredient("Hen eggs", quantity = 2.0, unit = MeasureUnit.ITEM),
            RecipeIngredient("Table salt", quantity = 1.0, unit = MeasureUnit.TSP),
        )))))
        val result = s.confirmMatches(agent, listOf("Hen eggs" to "eggs", "Table salt" to "salt"))
        assertEquals("proposed", result.status)
        assertEquals(1, s.store.proposals.size)
        s.decide(admin, result.proposalId!!, true)
        assertEquals(listOf("eggs", "salt"), s.recipe("r").ingredients.map { it.foodId })
    }
}
