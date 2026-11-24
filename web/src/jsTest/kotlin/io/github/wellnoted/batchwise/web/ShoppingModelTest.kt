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

class ShoppingModelTest {
    private class MemoryChecks : CheckStore {
        val saved = mutableMapOf<String, Set<String>>()
        override fun read(key: String) = saved[key].orEmpty()
        override fun write(key: String, keys: Set<String>) { saved[key] = keys }
    }

    private class Server : Transport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val answers = mutableMapOf<String, HttpResult>()
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
            calls += Triple(method, path, body)
            // The most specific matching route wins.
            return answers.entries.filter { "$method $path".startsWith(it.key) }.maxByOrNull { it.key.length }?.value
                ?: HttpResult(404, """{"error":"no route $method $path"}""")
        }
    }

    private val list = """{"stores":{"walmart":{"Produce":[
        {"key":"spinach","name":"Spinach","buy":"1 bag","foodId":"spinach","pantryCheck":false},
        {"key":"paper towels","name":"Paper towels","extraIds":["x1"]}],
      "Canned":[{"key":"beans","name":"Black beans","need":"2 cans","foodId":"beans","atHome":["1 opened at home"]}]}},
      "coveredByInventory":["Rice"],"problems":[]}"""

    private fun server() = Server().apply {
        answers["GET /api/shopping-list"] = HttpResult(200, list)
        answers["POST /api/"] = HttpResult(200, """{"result":{"status":"applied","changes":[]},"status":"applied","changes":[]}""")
        answers["DELETE /api/"] = HttpResult(200, """{"status":"applied","changes":[]}""")
    }

    @Test
    fun theListIsForTheWeekAndCheckOffsBelongToItsDates() = runTest {
        val checks = MemoryChecks()
        val s = server()
        val model = ShoppingModel(BatchWiseApi(s), "2026-11-04", checks)
        model.load()
        assertEquals("/api/shopping-list?from=2026-11-02&to=2026-11-08", s.calls.last().second)
        assertEquals(listOf("Spinach", "Paper towels", "Black beans"), model.lines.map { it.third.name })

        model.toggle("spinach")
        assertEquals(setOf("spinach"), checks.saved["bw-checked:2026-11-02:2026-11-08"])
        model.shiftWeeks(1)
        assertTrue(model.checked.isEmpty(), "next week's list has its own check-offs")
        model.shiftWeeks(-1)
        assertEquals(setOf("spinach"), model.checked)
    }

    @Test
    fun routingExtrasAndPuttingAway() = runTest {
        val s = server()
        val model = ShoppingModel(BatchWiseApi(s), "2026-11-04", MemoryChecks())
        model.load()
        val beans = model.lines.single { it.third.key == "beans" }.third
        model.route(beans, "home", "home")
        val routed = Json.parseToJsonElement(s.calls.last { it.first == "POST" }.third!!).jsonObject
        assertEquals("beans", routed["food_id"]!!.jsonPrimitive.content)
        assertEquals("home", routed["store_id"]!!.jsonPrimitive.content)

        model.removeExtras(model.lines.single { it.third.key == "paper towels" }.third)
        assertTrue(s.calls.any { it.first == "DELETE" && it.second == "/api/lists/extras/x1" })

        model.addExtra(" Dish soap ", "  ")
        val extra = Json.parseToJsonElement(s.calls.last { it.second == "/api/lists/extras" }.third!!).jsonArray.single().jsonObject
        assertEquals("Dish soap", extra["name"]!!.jsonPrimitive.content)
        assertNull(extra["note"], "an empty note isn't sent")

        model.toggle("spinach"); model.toggle("beans")
        assertTrue(model.putAwayChecked())
        val bought = Json.parseToJsonElement(s.calls.last { it.second == "/api/inventory/purchases" }.third!!).jsonObject["items"]!!.jsonArray
        assertEquals(listOf("Spinach", "Black beans"), bought.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertTrue(model.checked.isEmpty(), "put-away lines are unchecked")
        assertFalse(model.putAwayChecked(), "nothing checked, nothing to do")
    }

    @Test
    fun cartsComeBackAsLinksOrAConnectStep() = runTest {
        val s = server().apply {
            answers["POST /api/tools/walmart_cart_links"] = HttpResult(200, """{"result":{"urls":["https://affil.walmart.com/cart/addToCart?items=1"],"lines":[{"sku":"1","name":"Spinach","quantity":1}],"unmapped":["Paper towels"],"notes":[]}}""")
            answers["POST /api/tools/kroger_cart"] = HttpResult(200, """{"result":{"status":"not_connected","lines":[],"unmapped":[],"notes":["Connect first"],"authorizeUrl":"https://api.kroger.com/v1/connect/oauth2/authorize?x"}}""")
        }
        val model = ShoppingModel(BatchWiseApi(s), "2026-11-04", MemoryChecks())
        val w = model.walmart()!!
        assertEquals(1, w.urls.size)
        assertEquals(listOf("1 × Spinach"), w.added)
        assertEquals(listOf("Paper towels"), w.unmapped)
        val k = model.kroger()!!
        assertTrue(k.connectUrl!!.startsWith("https://api.kroger.com/"))
        val sent = Json.parseToJsonElement(s.calls.last().third!!).jsonObject
        assertEquals("2026-11-02", sent["from"]!!.jsonPrimitive.content)
        assertEquals("2026-11-08", sent["to"]!!.jsonPrimitive.content)
    }

    @Test
    fun theListAsText() = runTest {
        val model = ShoppingModel(BatchWiseApi(server()), "2026-11-04", MemoryChecks())
        model.load()
        model.toggle("beans")
        val text = model.asText(mapOf("walmart" to "Walmart"))
        assertTrue(text.startsWith("Walmart\n  Produce\n  - Spinach: 1 bag"), text)
        assertTrue("  - Black beans: 2 cans ✓" in text)
    }

    @Test
    fun aTripsListAddsItsOwnItemsAndSendsItsOwnCart() = runTest {
        val s = server()
        s.answers["POST /api/tools/walmart_cart_links"] = HttpResult(200, """{"result":{"urls":["https://walmart.example/cart"],"lines":[],"unmapped":[],"notes":[]}}""")
        s.answers["POST /api/tools/kroger_cart"] = HttpResult(200, """{"result":{"status":"added","lines":[],"unmapped":[],"notes":[],"authorize_url":"https://kroger.example/connect"}}""")
        var trip: String? = "trip-ande"
        val checks = MemoryChecks()
        val model = ShoppingModel(BatchWiseApi(s), "2026-11-04", checks) { trip }
        model.load()
        assertEquals("/api/shopping-list?from=2026-11-02&to=2026-11-08&trip=trip-ande", s.calls.last().second)

        model.addExtra("Sunscreen", null)
        assertTrue(s.calls.any { it.first == "POST" && it.second == "/api/lists/extras?trip=trip-ande" }, "the item goes on the trip's list")

        model.walmart()
        val walmart = Json.parseToJsonElement(s.calls.last { it.second == "/api/tools/walmart_cart_links" }.third!!).jsonObject
        assertEquals("trip-ande", walmart["trip"]!!.jsonPrimitive.content)
        val kroger = model.kroger()
        val sent = Json.parseToJsonElement(s.calls.last { it.second == "/api/tools/kroger_cart" }.third!!).jsonObject
        assertEquals("trip-ande", sent["trip"]!!.jsonPrimitive.content)
        assertEquals("https://kroger.example/connect", kroger!!.connectUrl, "the sign-in link comes back whichever way the server spells it")

        // Back home the same screen asks for the household's list and sends no trip.
        trip = null
        model.walmart()
        assertFalse("trip" in Json.parseToJsonElement(s.calls.last { it.second == "/api/tools/walmart_cart_links" }.third!!).jsonObject)
        model.addExtra("Paper towels", null)
        assertTrue(s.calls.any { it.first == "POST" && it.second == "/api/lists/extras" })
    }
}
