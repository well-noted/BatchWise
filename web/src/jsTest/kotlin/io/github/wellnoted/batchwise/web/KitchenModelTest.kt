package io.github.wellnoted.batchwise.web

import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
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

class KitchenModelTest {
    private class Server : Transport {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val answers = mutableMapOf<String, HttpResult>()
        override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
            calls += Triple(method, path, body)
            if (method != "GET") assertEquals("1", headers[BatchWiseApi.CSRF_HEADER])
            return answers["$method $path"] ?: answers.entries.firstOrNull { "$method $path".startsWith(it.key) }?.value
                ?: HttpResult(404, """{"error":"no route $method $path"}""")
        }
    }

    private val items = """[
      {"id":"milk","name":"Milk","quantity":{"amount":1.0,"unit":"ITEM"},"location":"FRIDGE","areaId":"fridge","area":{"id":"fridge","name":"Fridge"},"level":"OPENED","useBy":"2026-11-03","daysLeft":2,"estimated":true,"basis":"opened milk","freshness":"soon","categoryEmoji":"🥛"},
      {"id":"beans","name":"Black beans","quantity":{"amount":3.0,"unit":"ITEM"},"location":"PANTRY","areaId":"pantry","area":{"id":"pantry","name":"Pantry"},"level":"IN_STOCK","daysLeft":400,"freshness":"fresh"},
      {"id":"rice","name":"Rice","location":"PANTRY","areaId":"pantry","level":"OUT","freshness":"fresh"}
    ]"""

    private fun server() = Server().apply {
        answers["GET /api/areas"] = HttpResult(200, """[{"id":"fridge","name":"Fridge","type":"fridge","items":1},{"id":"pantry","name":"Pantry","type":"pantry","items":2}]""")
        answers["GET /api/inventory/view"] = HttpResult(200, items)
        answers["POST /api/"] = HttpResult(200, """{"status":"applied","changes":[]}""")
        answers["DELETE /api/"] = HttpResult(200, """{"status":"applied","changes":[]}""")
    }

    @Test
    fun itemsAreShownByAreaSoonestFirstAndOutLast() = runTest {
        val model = KitchenModel(BatchWiseApi(server()))
        model.load()
        assertEquals(listOf("Milk", "Black beans", "Rice"), model.shown.map { it.name })
        model.area = "pantry"
        assertEquals(listOf("Black beans", "Rice"), model.shown.map { it.name })
        model.filter = "BEAN"
        assertEquals(listOf("Black beans"), model.shown.map { it.name })
        val milk = model.items!!.first()
        assertEquals("1", milk.countText?.substringBefore(' '))
        assertEquals("2 days left", milk.useByText)
    }

    @Test
    fun eachActionIsItsOwnTargetedChange() = runTest {
        val s = server()
        val model = KitchenModel(BatchWiseApi(s))
        model.load()
        val beans = model.items!!.first { it.id == "beans" }
        assertTrue(model.adjust(beans, -1.0))
        assertTrue(model.level(beans, StockLevel.LOW))
        assertTrue(model.move(beans, "fridge"))
        assertTrue(model.useBy(beans, "2026-12-01"))
        assertTrue(model.remove(beans))
        val writes = s.calls.filter { it.first != "GET" }
        assertEquals(
            listOf("/api/inventory/beans/adjust", "/api/inventory/beans/level", "/api/inventory/beans/move", "/api/inventory/beans/expiry", "/api/inventory/beans"),
            writes.map { it.second },
        )
        // JS prints -1.0 as -1; the server reads both as the same number.
        assertEquals(-1.0, Json.parseToJsonElement(writes[0].third!!).jsonObject["by"]!!.jsonPrimitive.content.toDouble())
        assertEquals("""{"level":"low"}""", writes[1].third)
        assertEquals("""{"area":"fridge"}""", writes[2].third)
        assertEquals("""{"expires":"2026-12-01"}""", writes[3].third)
        assertEquals("Removed Black beans", model.note)
    }

    @Test
    fun aShopGoesAwayInOneRequest() = runTest {
        val s = server()
        val model = KitchenModel(BatchWiseApi(s))
        model.putAway(listOf(Purchase("Black beans", quantity = Quantity(2.0, MeasureUnit.ITEM)), Purchase("Spinach", quantity = Quantity(1.0, MeasureUnit.ITEM), areaId = "fridge")))
        val post = s.calls.single { it.first == "POST" }
        assertEquals("/api/inventory/purchases", post.second)
        val sent = Json.parseToJsonElement(post.third!!).jsonObject["items"]!!.jsonArray
        assertEquals(2, sent.size)
        assertEquals("fridge", sent[1].jsonObject["areaId"]!!.jsonPrimitive.content)
    }

    @Test
    fun aRefusalIsShownAndNothingReloads() = runTest {
        val s = server().apply { answers["POST /api/inventory/rice/adjust"] = HttpResult(400, """{"error":"Rice isn't counted"}""") }
        val model = KitchenModel(BatchWiseApi(s))
        model.load()
        val before = s.calls.size
        assertFalse(model.adjust(model.items!!.first { it.id == "rice" }, -1.0))
        assertEquals("Rice isn't counted", model.error)
        assertNull(model.note)
        assertEquals(before + 1, s.calls.size)
    }

    @Test
    fun otherViewsLoadTheirOwnData() = runTest {
        val s = server().apply {
            answers["GET /api/cookable?limit=40"] = HttpResult(200, """[{"recipeId":"r1","title":"Bean chili","readiness":"READY","uses":[{"itemId":"beans","name":"Black beans","daysLeft":400}]}]""")
            answers["GET /api/processes"] = HttpResult(200, """[{"itemId":"k1","name":"Kimchi","kind":"ferment","stage":"Ferment","stageIndex":0,"stages":2,"day":3,"minDays":3,"maxDays":7,"readyToMoveOn":true,"nextStage":"Fridge"}]""")
        }
        val model = KitchenModel(BatchWiseApi(s))
        model.show(KitchenView.COOK)
        assertEquals("Bean chili", model.cookable!!.single().title)
        model.show(KitchenView.BATCHES)
        assertEquals("Fridge", model.processes!!.single().nextStage)
        model.process(model.processes!!.single(), "advance")
        assertTrue(s.calls.any { it.first == "POST" && it.second == "/api/processes/k1/advance" })
    }
}
