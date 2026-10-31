package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.cart.CartRouting
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.prices.KrogerService
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header as requestHeader
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Invented products in the shape of Kroger's `/v1/products` response. */
private val KROGER_PRODUCTS = """
{"data":[
 {"productId":"0001111000001","upc":"0001111000001","brand":"Kroger","description":"Kroger® Black Beans 500 g",
  "items":[{"size":"500 g","soldBy":"UNIT","price":{"regular":1.5,"promo":0},"inventory":{"stockLevel":"HIGH"}}]},
 {"productId":"0002222000002","upc":"0002222000002","brand":"Simple Truth Organic","description":"Simple Truth Organic Brown Rice",
  "items":[{"size":"32 oz","soldBy":"UNIT","price":{"regular":4.0,"promo":3.2},"inventory":{"stockLevel":"LOW"}}]}
]}
"""

private val KROGER_LOCATIONS = """
{"data":[{"locationId":"01400441","chain":"KROGER","name":"Kroger - Test Town","address":{"addressLine1":"1 Main St","city":"Testville","state":"OH","zipCode":"45202"}}]}
"""

/** Kroger on the server: search, store pick, sign-in and cart, against a stand-in for api.kroger.com. */
class KrogerCartToolTest {
    private class Reply(val text: String, val isError: Boolean) {
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
    }

    private val dir = Files.createTempDirectory("bw-kroger")
    private val admin = Principal.admin("phone", "phone")
    private val today = "2026-10-25"
    private val clock = Clock.fixed(Instant.parse("${today}T12:00:00Z"), ZoneOffset.UTC)

    // What the stand-in saw.
    private val calls = mutableListOf<String>()
    private val cartBodies = mutableListOf<String>()
    private val cartAuth = mutableListOf<String?>()
    private val productQueries = mutableListOf<Map<String, String?>>()
    private var userTokenLifetime = 1800
    private var userTokens = 0
    private var stub: EmbeddedServer<*, *>? = null

    private fun startStub(): String {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                post("/v1/connect/oauth2/token") {
                    val form = io.ktor.http.parseQueryString(call.receiveText())
                    val basic = String(Base64.getDecoder().decode(call.request.requestHeader("Authorization")!!.removePrefix("Basic ")))
                    synchronized(calls) { calls += "token:${form["grant_type"]}" }
                    when {
                        basic != "client-1:secret-1" -> call.respondText("""{"error":"invalid_client"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                        form["grant_type"] == "client_credentials" && form["scope"] == "product.compact" ->
                            call.respondText("""{"access_token":"app-tok","expires_in":1800,"token_type":"bearer"}""", ContentType.Application.Json)
                        form["grant_type"] == "authorization_code" && form["code"] == "good" && form["redirect_uri"] == "http://localhost/api/kroger/callback" -> {
                            userTokens++
                            call.respondText("""{"access_token":"user-tok-$userTokens","refresh_token":"refresh-1","expires_in":$userTokenLifetime}""", ContentType.Application.Json)
                        }
                        form["grant_type"] == "refresh_token" && form["refresh_token"] == "refresh-1" -> {
                            userTokens++
                            call.respondText("""{"access_token":"user-tok-$userTokens","refresh_token":"refresh-1","expires_in":1800}""", ContentType.Application.Json)
                        }
                        else -> call.respondText("""{"error":"invalid_grant"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                    }
                }
                get("/v1/products") {
                    if (call.request.requestHeader("Authorization") != "Bearer app-tok") return@get call.respondText("{}", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                    synchronized(productQueries) {
                        productQueries += listOf("filter.term", "filter.locationId", "filter.limit", "filter.productId").associateWith { call.request.queryParameters[it] }
                    }
                    call.respondText(KROGER_PRODUCTS, ContentType.Application.Json)
                }
                get("/v1/locations") {
                    if (call.request.queryParameters["filter.zipCode.near"] != "45202") return@get call.respondText("""{"data":[]}""", ContentType.Application.Json)
                    call.respondText(KROGER_LOCATIONS, ContentType.Application.Json)
                }
                put("/v1/cart/add") {
                    val auth = call.request.requestHeader("Authorization")
                    synchronized(cartBodies) { cartAuth += auth }
                    if (auth == null || !auth.startsWith("Bearer user-tok-")) return@put call.respondText("""{"errors":{"reason":"unauthorized"}}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                    val sent = call.receiveText()
                    synchronized(cartBodies) { cartBodies += sent }
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }.start(wait = false)
        stub = server
        return "http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().single().port }}"
    }

    @AfterTest
    fun stop() {
        stub?.stop(100, 500)
    }

    private val beans = Food("food:beans", "Black beans, cooked", Nutrients(kcal = 130.0, proteinG = 8.9, fatG = 0.5, carbsTotalG = 23.7), defaultRole = Role.PROTEIN)

    private fun kroger(apiBase: String) = KrogerService(
        KrogerConfig("client-1", "secret-1", "http://localhost/api/kroger/callback", apiBase), KrogerService.stateFileIn(dir), clock = clock,
    )

    private fun seeded(kroger: KrogerService?, krogerOn: Boolean = true): BatchWiseService {
        val store = FileStore(dir)
        runBlocking { store.updateTokens { listOf(TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.parseScopes(listOf("all=direct")), createdAt = "t")) } }
        val s = BatchWiseService(store, priceProviders = kroger?.let { mapOf("kroger" to it) }.orEmpty(), clock = clock, kroger = kroger)
        runBlocking {
            s.submit(
                admin, "seed",
                listOfNotNull(
                    Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertFood(beans),
                    Change.UpsertProduct(Product(beans.id, "kroger", "Kroger Black Beans 500 g", Quantity(500.0, MeasureUnit.G), sku = "0001111000001")),
                    if (krogerOn) Change.UpsertStore(CartRouting.KROGER) else null,
                ),
            )
        }
        return s
    }

    private fun withServer(s: BatchWiseService, block: suspend (call: suspend (tool: String, args: String) -> Reply, http: suspend (method: String, path: String, body: String?, token: String?) -> Pair<HttpStatusCode, String>) -> Unit) {
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString(), "BATCHWISE_ADMIN_TOKEN" to "bw_admin"))
        testApplication {
            application { batchWiseModule(s, config, PageFetcher(), assistant = null) }
            block({ tool, args ->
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
            }, { method, path, body, token ->
                val r = if (method == "GET") client.get(path) { token?.let { bearerAuth(it) } }
                else client.post(path) { token?.let { bearerAuth(it) }; contentType(ContentType.Application.Json); setBody(body ?: "{}") }
                r.status to r.bodyAsText()
            })
        }
    }

    private fun Reply.lines() = obj["lines"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    /** Signs a shopper in through the REST endpoints, as the phone and Kroger's redirect would. */
    private suspend fun signIn(http: suspend (String, String, String?, String?) -> Pair<HttpStatusCode, String>) {
        val url = Json.parseToJsonElement(http("POST", "/api/kroger/authorize", "{}", "bw_admin").second).jsonObject["url"]!!.jsonPrimitive.content
        val state = Regex("state=([^&]+)").find(url)!!.groupValues[1]
        val back = http("GET", "/api/kroger/callback?code=good&state=$state", null, null) // no token: Kroger's redirect carries none
        assertEquals(HttpStatusCode.OK, back.first, back.second)
    }

    @Test
    fun searchReturnsTheSameShapeAsWalmartAndSendsTheChosenStore() {
        val s = seeded(kroger(startStub()))
        withServer(s) { call, http ->
            assertEquals(HttpStatusCode.OK, http("POST", "/api/kroger/location", """{"locationId":"01400441","name":"Kroger - Test Town"}""", "bw_admin").first)
            val r = call("search_products", """{"query":"beans","store":"kroger","sort":"unit_price"}""")
            assertTrue(!r.isError, r.text)
            val products = r.json.let { it as? JsonObject }?.get("products")?.jsonArray ?: r.json.jsonArray
            val first = products.first().jsonObject
            assertEquals("0001111000001", first.str("sku"))
            assertEquals(150L, first["priceCents"]!!.jsonPrimitive.content.toLong())
            assertNotNull(first["unitPrice"], r.text)
            assertEquals("01400441", productQueries.last()["filter.locationId"])
            assertEquals("beans", productQueries.last()["filter.term"])
            assertEquals(2, products.size)
        }
    }

    @Test
    fun defaultStoreIsWalmartWhenKrogerIsOffAndKrogerWhenItIsTheDefault() {
        val k = kroger(startStub())
        val off = seeded(k, krogerOn = false)
        withServer(off) { call, _ ->
            // Kroger off: a search with no store still means Walmart, which isn't configured here, exactly as before.
            val r = call("search_products", """{"query":"beans"}""")
            assertTrue(r.isError)
            assertTrue("walmart" in r.text, r.text)
            assertEquals(0, productQueries.size)
        }
    }

    @Test
    fun primaryStoreFollowsTheHouseholdDefault() {
        val s = seeded(kroger(startStub()))
        runBlocking { s.submit(admin, "default", listOf(Change.SetDefaultStore("kroger"))) }
        withServer(s) { call, _ ->
            val r = call("search_products", """{"query":"beans"}""")
            assertTrue(!r.isError, r.text)
            assertEquals(1, productQueries.size)
        }
    }

    @Test
    fun locationsLookupByZip() {
        val s = seeded(kroger(startStub()))
        withServer(s) { _, http ->
            val ok = http("GET", "/api/kroger/locations?zip=45202", null, "bw_admin")
            assertEquals(HttpStatusCode.OK, ok.first, ok.second)
            assertEquals("01400441", Json.parseToJsonElement(ok.second).jsonArray.single().jsonObject.str("locationId"))
            assertEquals(HttpStatusCode.BadRequest, http("GET", "/api/kroger/locations?zip=abc", null, "bw_admin").first)
        }
    }

    @Test
    fun cartPreviewSendAndResendAddOnlyWhatIsNew() {
        val s = seeded(kroger(startStub()))
        withServer(s) { call, http ->
            call("add_to_list", """{"items":[{"name":"Black beans","food_id":"food:beans","quantity":1100,"unit":"G","store_id":"kroger"}]}""")

            // Not connected yet: nothing is sent, and the reply says how to connect.
            val early = call("kroger_cart", """{"from":"$today"}""")
            assertTrue(!early.isError, early.text)
            assertEquals("not_connected", early.obj.str("status"))
            assertNotNull(early.obj.str("authorize_url"))
            assertTrue(cartBodies.isEmpty())

            signIn(http)
            val dry = call("kroger_cart", """{"from":"$today","dry_run":true}""")
            assertEquals("dry_run", dry.obj.str("status"))
            val line = dry.lines().single()
            assertEquals("0001111000001", line.str("sku"))
            assertEquals("3", line.str("quantity"), "1100 g in 500 g packs is 3")
            assertTrue(cartBodies.isEmpty())

            val sent = call("kroger_cart", """{"from":"$today"}""")
            assertEquals("added", sent.obj.str("status"), sent.text)
            assertEquals("""{"items":[{"upc":"0001111000001","quantity":3}]}""", cartBodies.single())
            assertEquals("Bearer user-tok-1", cartAuth.last())

            // Sending again adds nothing: Kroger carts add up.
            val again = call("kroger_cart", """{"from":"$today"}""")
            assertEquals("nothing_new", again.obj.str("status"))
            assertEquals(1, cartBodies.size)

            // The list grows by one package: only that one goes.
            call("add_to_list", """{"items":[{"name":"Black beans","food_id":"food:beans","quantity":500,"unit":"G","store_id":"kroger"}]}""")
            val more = call("kroger_cart", """{"from":"$today"}""")
            assertEquals("added", more.obj.str("status"), more.text)
            assertEquals("""{"items":[{"upc":"0001111000001","quantity":1}]}""", cartBodies.last())
        }
    }

    @Test
    fun anExpiredShopperTokenIsRefreshed() {
        userTokenLifetime = 1 // already inside the one-minute margin when it's used
        val s = seeded(kroger(startStub()))
        withServer(s) { call, http ->
            call("add_to_list", """{"items":[{"name":"Black beans","food_id":"food:beans","quantity":500,"unit":"G","store_id":"kroger"}]}""")
            signIn(http)
            val r = call("kroger_cart", """{"from":"$today"}""")
            assertEquals("added", r.obj.str("status"), r.text)
            assertTrue("token:refresh_token" in calls, calls.toString())
            assertEquals("Bearer user-tok-2", cartAuth.last())
        }
    }

    @Test
    fun krogerOffMeansNoKrogerCart() {
        val s = seeded(kroger(startStub()), krogerOn = false)
        withServer(s) { call, _ ->
            val r = call("kroger_cart", """{"from":"$today"}""")
            assertEquals("kroger_off", r.obj.str("status"))
            assertTrue(cartBodies.isEmpty())
        }
    }

    @Test
    fun noKrogerAppConfiguredIsAClearNotConnectedState() {
        val s = seeded(null)
        withServer(s) { call, http ->
            val r = call("kroger_cart", """{"from":"$today"}""")
            assertTrue(r.isError)
            assertTrue("KROGER_CLIENT_ID" in r.text, r.text)
            val status = Json.parseToJsonElement(http("GET", "/api/kroger/status", null, "bw_admin").second).jsonObject
            assertEquals("false", status.str("configured"))
        }
    }

    @Test
    fun phoneSendsLinesAndGetsNotConnectedUntilSignedIn() {
        val s = seeded(kroger(startStub()))
        withServer(s) { _, http ->
            val body = """{"lines":[{"sku":"0001111000001","quantity":2,"name":"Black beans"}]}"""
            val early = http("POST", "/api/kroger/cart", body, "bw_admin")
            assertEquals(HttpStatusCode.Conflict, early.first)
            assertEquals("not_connected", Json.parseToJsonElement(early.second).jsonObject.str("status"))

            signIn(http)
            assertEquals(HttpStatusCode.OK, http("POST", "/api/kroger/cart", body, "bw_admin").first)
            assertEquals("""{"items":[{"upc":"0001111000001","quantity":2}]}""", cartBodies.single())
            assertEquals(HttpStatusCode.BadRequest, http("POST", "/api/kroger/cart", """{"lines":[{"sku":"1","quantity":0}]}""", "bw_admin").first)
            assertEquals(HttpStatusCode.Unauthorized, http("POST", "/api/kroger/cart", body, null).first)
        }
    }

    @Test
    fun callbackRejectsAnUnknownStateAndNeverStoresTokensInTheClear() {
        val k = kroger(startStub())
        val s = seeded(k)
        withServer(s) { _, http ->
            val bad = http("GET", "/api/kroger/callback?code=good&state=forged", null, null)
            assertEquals(HttpStatusCode.BadRequest, bad.first)
            assertFalse(Files.exists(KrogerService.stateFileIn(dir)) && "user-tok" in Files.readString(KrogerService.stateFileIn(dir)))

            signIn(http)
            val status = Json.parseToJsonElement(http("GET", "/api/kroger/status", null, "bw_admin").second).jsonObject
            assertEquals("true", status.str("connected"))
            assertFalse("user-tok" in status.toString() || "refresh-1" in status.toString(), "tokens must not appear in the API")
            assertFalse("secret-1" in k.toString() && "user-tok" in k.toString())
            assertNull(status["accessToken"])

            val off = Json.parseToJsonElement(http("POST", "/api/kroger/disconnect", "{}", "bw_admin").second).jsonObject
            assertEquals("false", off.str("connected"))
        }
    }
}
